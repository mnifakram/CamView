import CryptoKit
import Foundation
import Security

enum KeychainError: Error {
    case unexpectedStatus(OSStatus)
}

/// Small wrapper over the Keychain for this app's own items. Items are readable after the first
/// unlock (so cameras can reconnect in the background) and never leave this device: they are not
/// in backups or iCloud Keychain.
enum Keychain {
    private static let service = "com.camviewtv.ios"

    static func read(_ account: String) -> Data? {
        var query = baseQuery(account)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        return status == errSecSuccess ? result as? Data : nil
    }

    static func write(_ data: Data, account: String) throws {
        let update = [kSecValueData as String: data]
        var status = SecItemUpdate(baseQuery(account) as CFDictionary, update as CFDictionary)
        if status == errSecItemNotFound {
            var add = baseQuery(account)
            add[kSecValueData as String] = data
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            status = SecItemAdd(add as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw KeychainError.unexpectedStatus(status) }
    }

    static func delete(_ account: String) {
        SecItemDelete(baseQuery(account) as CFDictionary)
    }

    /// Deletes every item of this app.
    static func deleteAll() {
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service]
        SecItemDelete(query as CFDictionary)
    }

    private static func baseQuery(_ account: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
    }
}

/// Encrypts camera passwords with AES-GCM under a random key kept in the Keychain, so the camera
/// file on disk (and in backups) never holds a readable password.
final class KeychainSecretBox: SecretBox {
    private static let account = "camera-password-key"
    private let key: SymmetricKey

    init() throws {
        if let data = Keychain.read(Self.account), data.count == 32 {
            key = SymmetricKey(data: data)
        } else {
            let newKey = SymmetricKey(size: .bits256)
            try Keychain.write(newKey.withUnsafeBytes { Data($0) }, account: Self.account)
            key = newKey
        }
    }

    func encrypt(_ plainText: String) throws -> String {
        let sealed = try AES.GCM.seal(Data(plainText.utf8), using: key)
        // `combined` is always present for the default 12-byte nonce.
        return sealed.combined!.base64EncodedString()
    }

    func decrypt(_ cipherText: String) -> String? {
        guard let data = Data(base64Encoded: cipherText),
              let box = try? AES.GCM.SealedBox(combined: data),
              let plain = try? AES.GCM.open(box, using: key) else { return nil }
        return String(data: plain, encoding: .utf8)
    }
}

/// Keychain items outlive the app: after it is deleted and installed again they would still hold the
/// old PIN (locking the user out) and the key of a camera file that no longer exists. App settings
/// are deleted with the app, so a missing marker there means this is a fresh install.
enum FreshInstall {
    static let markerKey = "installMarker"

    static func clearLeftovers(defaults: UserDefaults = .standard, clearKeychain: () -> Void = Keychain.deleteAll) {
        guard !defaults.bool(forKey: markerKey) else { return }
        clearKeychain()
        defaults.set(true, forKey: markerKey)
    }
}
