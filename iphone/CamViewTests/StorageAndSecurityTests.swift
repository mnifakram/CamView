@testable import CamView
import XCTest

/// Reversible "encryption" so tests can see what is stored.
private final class FakeSecretBox: SecretBox {
    func encrypt(_ plainText: String) throws -> String { "enc:" + plainText }
    func decrypt(_ cipherText: String) -> String? {
        cipherText.hasPrefix("enc:") ? String(cipherText.dropFirst(4)) : nil
    }
}

private final class MemoryPinStorage: PinStorage {
    var data: Data?
    func load() -> Data? { data }
    func save(_ data: Data) throws { self.data = data }
    func clear() { data = nil }
}

final class CameraCodecTests: XCTestCase {
    func testRoundTripKeepsEverythingAndEncryptsPasswords() throws {
        let group = CameraGroup(id: "g", name: "Yard", hiddenFromLive: true)
        let camera = Camera(id: "c", name: "Yard 1", brand: .dahua, host: "10.0.0.2", port: 5554, username: "admin",
                            password: "s3cret", channel: 7, customSubUrl: "rtsp://10.0.0.2/sub", groupId: "g", hiddenFromLive: true)
        let data = try CameraCodec.encode(CameraData(cameras: [camera], groups: [group]), secrets: FakeSecretBox())
        let text = String(decoding: data, as: UTF8.self)
        XCTAssertFalse(text.contains("\"password\""))
        XCTAssertTrue(text.contains("enc:s3cret"))

        let decoded = try CameraCodec.decode(data, secrets: FakeSecretBox())
        XCTAssertEqual(decoded.data.cameras, [camera])
        XCTAssertEqual(decoded.data.groups, [group])
        XCTAssertFalse(decoded.isOlderVersion)
        XCTAssertFalse(decoded.hasPlainTextPasswords)
    }

    func testReadsAndroidStyleFilesWithPlainPasswordsAndVersionOneGroups() throws {
        let json = """
        {"version":1,"groups":[{"id":"g1","name":"  "},{"id":"g2","name":"Office"},{"id":"g2","name":"dup"}],
         "cameras":[
          {"id":"a","name":"A","brand":"reolink","host":"h","port":99999,"channel":0,"password":"plain","groups":["gone","g2"]},
          {"id":"a","name":"B","brand":"weird","passwordEnc":"garbage"}
         ]}
        """
        let decoded = try CameraCodec.decode(Data(json.utf8), secrets: FakeSecretBox())
        XCTAssertEqual(decoded.data.groups.map(\.name), ["Group 1", "Office"])
        XCTAssertEqual(decoded.data.cameras[0].groupId, "g2")
        XCTAssertEqual(decoded.data.cameras[0].port, 554)
        XCTAssertEqual(decoded.data.cameras[0].channel, 1)
        XCTAssertEqual(decoded.data.cameras[0].password, "plain")
        XCTAssertNotEqual(decoded.data.cameras[1].id, "a", "duplicate ids get a new one")
        XCTAssertEqual(decoded.data.cameras[1].brand, .custom)
        XCTAssertEqual(decoded.undecryptablePasswords, 1)
        XCTAssertTrue(decoded.hasPlainTextPasswords)
        XCTAssertTrue(decoded.isOlderVersion)
        XCTAssertFalse(decoded.needsRewrite, "saving would erase the password that cannot be read")
    }

    func testNvrChannelsAreStoredWithoutAnAddressOfTheirOwn() throws {
        let nvr = Nvr(name: "Shop", brand: .dahua, host: "10.0.0.9", username: "admin", password: "pw", firstChannel: 2, lastChannel: 6)
        let data = CameraData(cameras: [nvr.camera(channel: 3, name: "Till")], nvrs: [nvr])
        let file = try CameraCodec.encode(data, secrets: FakeSecretBox())
        let root = try XCTUnwrap(JSONSerialization.jsonObject(with: file) as? [String: Any])
        let camera = try XCTUnwrap((root["cameras"] as? [[String: Any]])?.first)
        XCTAssertNil(camera["host"])
        XCTAssertNil(camera["username"])
        XCTAssertNil(camera["passwordEnc"])
        let decoded = try CameraCodec.decode(file, secrets: FakeSecretBox())
        XCTAssertEqual(decoded.data, data)
        XCTAssertFalse(decoded.isOlderVersion)
    }

    func testOlderFileGetsNvrsForSharedAddresses() throws {
        func camera(_ id: String, _ channel: Int) -> String {
            #"{"id":"\#(id)","name":"\#(id)","brand":"reolink","host":"10.0.0.2","username":"admin","passwordEnc":"enc:pw","channel":\#(channel)}"#
        }
        let json = #"{"version":2,"cameras":[\#(camera("a", 1)),\#(camera("b", 4))]}"#
        let decoded = try CameraCodec.decode(Data(json.utf8), secrets: FakeSecretBox())
        let nvr = try XCTUnwrap(decoded.data.nvrs.first)
        XCTAssertEqual(decoded.data.nvrs.count, 1)
        XCTAssertEqual(nvr.password, "pw")
        XCTAssertEqual(nvr.channels, 1...4)
        XCTAssertEqual(decoded.data.cameras.map(\.nvrId), [nvr.id, nvr.id])
        XCTAssertTrue(decoded.isOlderVersion)
        XCTAssertTrue(decoded.needsRewrite)
    }

    func testCurrentFileKeepsCamerasThatWereLeftSeparate() throws {
        let separate = [1, 2].map { Camera(name: "C\($0)", brand: .reolink, host: "h", channel: $0) }
        let file = try CameraCodec.encode(CameraData(cameras: separate), secrets: FakeSecretBox())
        XCTAssertTrue(try CameraCodec.decode(file, secrets: FakeSecretBox()).data.nvrs.isEmpty)
    }

    func testRejectsJsonThatIsNotACameraList() {
        XCTAssertThrowsError(try CameraCodec.decode(Data("{\"foo\":1}".utf8), secrets: FakeSecretBox()))
        XCTAssertThrowsError(try CameraCodec.decode(Data("not json".utf8), secrets: FakeSecretBox()))
    }
}

@MainActor
final class CameraStoreTests: XCTestCase {
    private var directory: URL!

    override func setUp() async throws {
        directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: directory)
    }

    private func makeStore() -> CameraStore {
        CameraStore(fileURL: directory.appendingPathComponent("cameras.json"), secrets: FakeSecretBox())
    }

    func testChangesAreSavedAndReloaded() {
        let store = makeStore()
        let group = store.addGroup(name: "Office")
        store.upsert(Camera(name: store.nextCameraName(groupId: group.id), brand: .reolink, host: "h", password: "pw", groupId: group.id))
        store.upsert(Camera(name: store.nextCameraName(groupId: group.id), brand: .reolink, host: "h", groupId: group.id))
        XCTAssertEqual(store.cameras.map(\.name), ["Office 1", "Office 2"])

        let reloaded = makeStore()
        XCTAssertEqual(reloaded.cameras, store.cameras)
        XCTAssertEqual(reloaded.cameras[0].password, "pw")
        XCTAssertEqual(reloaded.groups, store.groups)
    }

    func testChangingAnNvrAddressIsSavedForEveryChannel() {
        let store = makeStore()
        var nvr = Nvr(name: "Shop", brand: .reolink, host: "10.0.0.2", password: "pw", lastChannel: 3)
        store.saveNvr(nvr, shownChannels: [1, 2, 3], newChannelsGroup: .namedAfterNvr, combine: false)
        nvr.host = "10.0.0.7"
        store.saveNvr(nvr, shownChannels: [1, 2, 3], newChannelsGroup: .namedAfterNvr, combine: false)
        let reloaded = makeStore()
        XCTAssertEqual(reloaded.cameras.map(\.host), ["10.0.0.7", "10.0.0.7", "10.0.0.7"])
        XCTAssertEqual(reloaded.cameras.map(\.name), ["Shop 1", "Shop 2", "Shop 3"])
        XCTAssertEqual(reloaded.data, store.data)
    }

    func testRenamingAGroupRenamesAutomaticNamesOnly() {
        let store = makeStore()
        let group = store.addGroup(name: "Office")
        store.upsert(Camera(name: "Office 1", brand: .custom, groupId: group.id))
        store.upsert(Camera(name: "Front desk", brand: .custom, groupId: group.id))
        store.renameGroup(group.id, to: "Admin")
        XCTAssertEqual(store.cameras.map(\.name), ["Admin 1", "Front desk"])
    }

    func testMovingToAnotherGroupRenumbersAutomaticNames() {
        let store = makeStore()
        let a = store.addGroup(name: "A")
        let b = store.addGroup(name: "B")
        store.upsert(Camera(id: "x", name: "A 1", brand: .custom, groupId: a.id))
        store.upsert(Camera(name: "B 1", brand: .custom, groupId: b.id))
        store.move("x", toGroup: b.id)
        XCTAssertEqual(store.camera("x")?.name, "B 2")
        XCTAssertEqual(store.cameras.map(\.name), ["B 1", "B 2"])
    }

    func testSwapOnlyWithinAGroup() {
        let store = makeStore()
        let a = store.addGroup(name: "A")
        store.upsert(Camera(id: "1", name: "A 1", brand: .custom, groupId: a.id))
        store.upsert(Camera(id: "2", name: "A 2", brand: .custom, groupId: a.id))
        store.upsert(Camera(id: "3", name: "Loose", brand: .custom))
        XCTAssertTrue(store.swap("1", "2"))
        XCTAssertEqual(store.cameras.map(\.id), ["2", "1", "3"])
        XCTAssertFalse(store.swap("1", "3"))
        XCTAssertEqual(store.cameras.map(\.id), ["2", "1", "3"])
    }

    func testDeletingAGroupKeepsItsCameras() {
        let store = makeStore()
        let a = store.addGroup(name: "A")
        store.upsert(Camera(id: "1", name: "A 1", brand: .custom, groupId: a.id))
        store.deleteGroup(a.id)
        XCTAssertTrue(store.groups.isEmpty)
        XCTAssertNil(store.camera("1")?.groupId)
    }

    func testCorruptFileIsKeptAside() throws {
        try Data("{broken".utf8).write(to: directory.appendingPathComponent("cameras.json"))
        let store = makeStore()
        XCTAssertTrue(store.cameras.isEmpty)
        XCTAssertTrue(FileManager.default.fileExists(atPath: directory.appendingPathComponent("cameras.corrupt.json").path))
    }

    func testKeychainSecretBoxRoundTrip() throws {
        let box = try KeychainSecretBox()
        let sealed = try box.encrypt("pässword")
        XCTAssertNotEqual(sealed, "pässword")
        XCTAssertEqual(box.decrypt(sealed), "pässword")
        XCTAssertNil(box.decrypt("not-base64!"))
    }
}

final class PinTests: XCTestCase {
    func testPolicy() {
        XCTAssertTrue(PinPolicy.isValid("1234"))
        XCTAssertTrue(PinPolicy.isValid("12345678"))
        XCTAssertFalse(PinPolicy.isValid("123"))
        XCTAssertFalse(PinPolicy.isValid("123456789"))
        XCTAssertFalse(PinPolicy.isValid("12a4"))
        XCTAssertEqual(PinPolicy.wait(afterFailures: 4), 0)
        XCTAssertEqual(PinPolicy.wait(afterFailures: 5), 30)
        XCTAssertEqual(PinPolicy.wait(afterFailures: 6), 60)
        XCTAssertEqual(PinPolicy.wait(afterFailures: 50), 15 * 60)
    }

    func testClockMovedBackDoesNotExtendTheWait() {
        let now = Date()
        XCTAssertEqual(PinPolicy.remainingWait(now: now, lockedUntil: now.addingTimeInterval(10_000), failures: 5), 30)
    }

    func testStoreChecksAndImposesWaits() throws {
        let store = PinStore(storage: MemoryPinStorage())
        XCTAssertFalse(store.isPinSet)
        try store.setPin("2468")
        XCTAssertTrue(store.isPinSet)
        XCTAssertEqual(store.pinLength, 4)

        let start = Date()
        for attempt in 1...4 {
            guard case .wrong(let left, 0) = store.check("0000", now: start) else { return XCTFail("attempt \(attempt)") }
            XCTAssertEqual(left, max(4 - attempt, 0))
        }
        XCTAssertEqual(store.check("0000", now: start), .wrong(attemptsBeforeWait: 0, wait: 30))
        XCTAssertEqual(store.check("2468", now: start.addingTimeInterval(10)), .mustWait(remaining: 20))
        XCTAssertEqual(store.check("2468", now: start.addingTimeInterval(31)), .correct)
        // A correct PIN resets the count.
        if case .wrong(_, let wait) = store.check("0000", now: start.addingTimeInterval(32)) { XCTAssertEqual(wait, 0) } else { XCTFail() }

        store.clearPin()
        XCTAssertFalse(store.isPinSet)
        XCTAssertEqual(store.check("anything"), .correct)
    }

    func testHashIsSaltedAndConstantForTheSameInput() {
        let salt = PinHasher.newSalt()
        XCTAssertEqual(PinHasher.hash("1234", salt: salt, iterations: 1_000), PinHasher.hash("1234", salt: salt, iterations: 1_000))
        XCTAssertNotEqual(PinHasher.hash("1234", salt: salt, iterations: 1_000), PinHasher.hash("1234", salt: PinHasher.newSalt(), iterations: 1_000))
    }
}

final class FreshInstallTests: XCTestCase {
    func testClearsKeychainOnlyOnTheFirstLaunchAfterInstall() throws {
        let suite = "FreshInstallTests-\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        var clears = 0

        FreshInstall.clearLeftovers(defaults: defaults) { clears += 1 }
        FreshInstall.clearLeftovers(defaults: defaults) { clears += 1 }

        XCTAssertEqual(clears, 1)
    }
}

final class RtspProbeTests: XCTestCase {
    /// Digest (MD5, no qop) for an RTSP DESCRIBE; the expected response was computed with `md5`.
    func testDigestAuthorization() {
        let challenge = #"Digest realm="IP Camera(12345)", nonce="0a4f113b", stale="FALSE""#
        let header = RtspProbe.authorization(challenge: challenge, url: "rtsp://10.0.0.2/stream", username: "admin", password: "pass")
        // MD5(MD5("admin:IP Camera(12345):pass"):0a4f113b:MD5("DESCRIBE:rtsp://10.0.0.2/stream"))
        XCTAssertTrue(header.hasPrefix(#"Digest username="admin", realm="IP Camera(12345)", nonce="0a4f113b", uri="rtsp://10.0.0.2/stream", response=""#))
        XCTAssertTrue(header.hasSuffix(#"response="2f4bc26804c7f0533b870ae74955b1cc""#))
    }

    func testBasicAuthorization() {
        XCTAssertEqual(RtspProbe.authorization(challenge: #"Basic realm="cam""#, url: "rtsp://h/", username: "a", password: "b"), "Basic YTpi")
    }

    func testDigestParameters() {
        let params = RtspProbe.digestParameters(#"Digest realm="a, b", nonce=xyz, algorithm="MD5""#)
        XCTAssertEqual(params["realm"], "a, b")
        XCTAssertEqual(params["nonce"], "xyz")
        XCTAssertEqual(params["algorithm"], "MD5")
    }

    func testResponseParsing() {
        let data = Data("RTSP/1.0 401 Unauthorized\r\nCSeq: 1\r\nWWW-Authenticate: Digest realm=\"x\"\r\n\r\n".utf8)
        let response = RtspProbe.Response.parse(data)
        XCTAssertEqual(response?.status, 401)
        XCTAssertEqual(response?.header("www-authenticate"), "Digest realm=\"x\"")
        XCTAssertNil(RtspProbe.Response.parse(Data("RTSP/1.0 200 OK\r\n".utf8)))
        XCTAssertEqual(RtspProbe.Response.parse(Data("HTTP/1.1 200 OK\r\n\r\n".utf8))?.status, 0)
    }

    func testDiagnoseReportsUnreachableAndUnknownHosts() async {
        // Nothing listens on port 9 of this machine.
        let refused = await RtspProbe.diagnose("rtsp://127.0.0.1:9/x")
        XCTAssertEqual(refused?.kind, .unreachable)
        let unknown = await RtspProbe.diagnose("rtsp://no-such-host.invalid/x")
        XCTAssertTrue(unknown?.kind == .unknownHost || unknown?.kind == .unreachable)
    }
}
