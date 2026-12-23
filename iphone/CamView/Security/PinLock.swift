import CommonCrypto
import Foundation
import Security

/// What a PIN may look like, and how long to wait after wrong attempts.
enum PinPolicy {
    static let minLength = 4
    static let maxLength = 8
    /// Wrong attempts allowed before each further wrong attempt imposes a wait.
    static let freeAttempts = 5
    static let firstWait: TimeInterval = 30
    static let maxWait: TimeInterval = 15 * 60
    private static let maxDoublings = 10

    static func isValid(_ pin: String) -> Bool {
        (minLength...maxLength).contains(pin.count) && pin.allSatisfy(\.isASCIIDigit)
    }

    /// The wait imposed after the `failures`-th consecutive wrong attempt: 30 s, 1 min, 2 min… up to 15 min.
    static func wait(afterFailures failures: Int) -> TimeInterval {
        if failures < freeAttempts { return 0 }
        let doublings = min(failures - freeAttempts, maxDoublings)
        return min(firstWait * Double(1 << doublings), maxWait)
    }

    /// Time left before another attempt is allowed. Capped at the wait the failures impose, so moving
    /// the phone's clock backwards cannot lock the user out for longer.
    static func remainingWait(now: Date, lockedUntil: Date, failures: Int) -> TimeInterval {
        min(max(lockedUntil.timeIntervalSince(now), 0), wait(afterFailures: failures))
    }

    /// Wrong attempts left before waits start; 0 once every wrong attempt imposes one.
    static func attemptsBeforeWait(failures: Int) -> Int { max(freeAttempts - 1 - failures, 0) }
}

/// PBKDF2-HMAC-SHA256 with a random salt, so the PIN itself is never stored. A short PIN can still be
/// guessed offline from the hash: the real protection is the wait after wrong attempts and the
/// Keychain, which keeps the hash on this device only.
enum PinHasher {
    static let iterations = 100_000
    private static let saltBytes = 16
    private static let keyBytes = 32

    static func newSalt() -> Data {
        var bytes = [UInt8](repeating: 0, count: saltBytes)
        let status = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        precondition(status == errSecSuccess, "No secure random bytes available")
        return Data(bytes)
    }

    static func hash(_ pin: String, salt: Data, iterations: Int = iterations) -> Data {
        var derived = [UInt8](repeating: 0, count: keyBytes)
        let password = Array(pin.utf8).map { Int8(bitPattern: $0) }
        let status = salt.withUnsafeBytes { saltBuffer in
            CCKeyDerivationPBKDF(
                CCPBKDFAlgorithm(kCCPBKDF2), password, password.count,
                saltBuffer.bindMemory(to: UInt8.self).baseAddress, salt.count,
                CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), UInt32(iterations),
                &derived, derived.count
            )
        }
        precondition(status == kCCSuccess, "PBKDF2 failed")
        return Data(derived)
    }

    /// Constant-time comparison, so timing does not reveal how much of the hash matched.
    static func matches(_ pin: String, salt: Data, iterations: Int, expected: Data) -> Bool {
        let actual = hash(pin, salt: salt, iterations: iterations)
        guard actual.count == expected.count else { return false }
        return zip(actual, expected).reduce(0) { $0 | ($1.0 ^ $1.1) } == 0
    }
}

/// The outcome of entering a PIN.
enum PinCheck: Equatable {
    case correct
    /// Wrong; `wait` is the wait now imposed (0 if none), `attemptsBeforeWait` what is left before waits start.
    case wrong(attemptsBeforeWait: Int, wait: TimeInterval)
    /// Not checked: the wait after earlier wrong attempts has not passed.
    case mustWait(remaining: TimeInterval)
}

/// Where the PIN record is kept. The app uses the Keychain; tests use memory.
protocol PinStorage: AnyObject {
    func load() -> Data?
    func save(_ data: Data) throws
    func clear()
}

final class KeychainPinStorage: PinStorage {
    private let account = "app-pin"
    func load() -> Data? { Keychain.read(account) }
    func save(_ data: Data) throws { try Keychain.write(data, account: account) }
    func clear() { Keychain.delete(account) }
}

/// The app's PIN, kept as a salted hash, plus the count of wrong attempts so the wait survives
/// closing the app.
final class PinStore {
    private struct Record: Codable {
        var hash: Data
        var salt: Data
        var iterations: Int
        var length: Int
        var failures: Int = 0
        var lockedUntil: Date = .distantPast
    }

    private let storage: PinStorage

    init(storage: PinStorage = KeychainPinStorage()) {
        self.storage = storage
    }

    private var record: Record? {
        storage.load().flatMap { try? JSONDecoder().decode(Record.self, from: $0) }
    }

    var isPinSet: Bool { record != nil }

    /// Digits in the PIN, so the lock screen can check it as soon as the last one is entered.
    var pinLength: Int { record?.length ?? PinPolicy.minLength }

    func setPin(_ pin: String) throws {
        precondition(PinPolicy.isValid(pin), "PIN must be \(PinPolicy.minLength)-\(PinPolicy.maxLength) digits")
        let salt = PinHasher.newSalt()
        try write(Record(hash: PinHasher.hash(pin, salt: salt), salt: salt, iterations: PinHasher.iterations, length: pin.count))
    }

    func clearPin() { storage.clear() }

    func remainingWait(now: Date = Date()) -> TimeInterval {
        guard let record else { return 0 }
        return PinPolicy.remainingWait(now: now, lockedUntil: record.lockedUntil, failures: record.failures)
    }

    func check(_ pin: String, now: Date = Date()) -> PinCheck {
        guard var record else { return .correct }
        let remaining = remainingWait(now: now)
        if remaining > 0 { return .mustWait(remaining: remaining) }

        if PinHasher.matches(pin, salt: record.salt, iterations: record.iterations, expected: record.hash) {
            record.failures = 0
            record.lockedUntil = .distantPast
            try? write(record)
            return .correct
        }
        record.failures += 1
        let wait = PinPolicy.wait(afterFailures: record.failures)
        record.lockedUntil = now.addingTimeInterval(wait)
        // If the count cannot be saved, the wait is still enforced for this session by the caller.
        try? write(record)
        return .wrong(attemptsBeforeWait: PinPolicy.attemptsBeforeWait(failures: record.failures), wait: wait)
    }

    private func write(_ record: Record) throws {
        try storage.save(JSONEncoder().encode(record))
    }
}

/// Keeps the app behind the PIN, when one is set: locked at launch and whenever the app goes to
/// the background. While locked, the app shows only the PIN screen, and its snapshot in the app
/// switcher is covered.
@MainActor
final class AppLock: ObservableObject {
    @Published private(set) var isLocked: Bool
    let pins: PinStore

    init(pins: PinStore = PinStore()) {
        self.pins = pins
        isLocked = pins.isPinSet
    }

    func unlock() { isLocked = false }

    func lockIfNeeded() {
        if pins.isPinSet { isLocked = true }
    }
}
