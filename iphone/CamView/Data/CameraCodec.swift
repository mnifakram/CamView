import Foundation

/// Encrypts secrets before they are written to disk.
protocol SecretBox {
    func encrypt(_ plainText: String) throws -> String
    /// Returns nil when the value cannot be decrypted (for example after the key was lost).
    func decrypt(_ cipherText: String) -> String?
}

enum CameraCodecError: Error {
    case notCameraJson
}

/// Serializes the cameras, their groups and the NVRs to JSON, in the same format as the Android TV
/// app. The list order is the order inside each group.
///
/// Version 1 let a camera be in several groups (`groups`); it is read as being in the first of them
/// that still exists. Version 2 stores one `group`. Version 3 adds `nvrs`: a camera with an `nvr` is
/// a channel of it and has no address or login of its own. In older files, cameras that share an
/// address and login become an NVR.
///
/// Passwords are stored encrypted (`passwordEnc`). A plain `password` field is also accepted on
/// load, so a hand-written camera file can be imported; the store re-saves it encrypted.
enum CameraCodec {
    static let version = 3
    /// The first version that stores NVRs.
    private static let nvrVersion = 3

    struct DecodeResult {
        let data: CameraData
        let undecryptablePasswords: Int
        /// True when some passwords were stored in plain text and should be re-saved encrypted.
        let hasPlainTextPasswords: Bool
        /// True when the file was written by an older version and should be re-saved in this one.
        let isOlderVersion: Bool

        /// True when the file should be saved again in its current form. Not while a password cannot be
        /// read: that save would erase it, and it may be readable on the next start.
        var needsRewrite: Bool { undecryptablePasswords == 0 && (hasPlainTextPasswords || isOlderVersion) }
    }

    static func encode(_ data: CameraData, secrets: SecretBox) throws -> Data {
        var cameraArray: [[String: Any]] = []
        for camera in data.cameras {
            var obj: [String: Any] = [
                "id": camera.id,
                "name": camera.name,
                "channel": camera.channel,
                "customMainUrl": camera.customMainUrl,
                "customSubUrl": camera.customSubUrl,
                "hiddenFromLive": camera.hiddenFromLive,
            ]
            if let group = camera.groupId { obj["group"] = group }
            if let nvrId = camera.nvrId {
                obj["nvr"] = nvrId
            } else {
                try setConnection(of: &obj, camera.brand, camera.host, camera.port, camera.username, camera.password, secrets)
            }
            cameraArray.append(obj)
        }
        let groupArray: [[String: Any]] = data.groups.map { ["id": $0.id, "name": $0.name, "hiddenFromLive": $0.hiddenFromLive] }
        let nvrArray: [[String: Any]] = try data.nvrs.map { nvr in
            var obj: [String: Any] = ["id": nvr.id, "name": nvr.name, "firstChannel": nvr.firstChannel, "lastChannel": nvr.lastChannel]
            try setConnection(of: &obj, nvr.brand, nvr.host, nvr.port, nvr.username, nvr.password, secrets)
            return obj
        }
        let root: [String: Any] = ["version": version, "groups": groupArray, "nvrs": nvrArray, "cameras": cameraArray]
        return try JSONSerialization.data(withJSONObject: root, options: [.prettyPrinted, .sortedKeys])
    }

    private static func setConnection(
        of obj: inout [String: Any], _ brand: Brand, _ host: String, _ port: Int, _ username: String, _ password: String, _ secrets: SecretBox
    ) throws {
        obj["brand"] = brand.rawValue
        obj["host"] = host
        obj["port"] = port
        obj["username"] = username
        if !password.isEmpty { obj["passwordEnc"] = try secrets.encrypt(password) }
    }

    /// Reads stored passwords, counting the ones that are lost or were stored in plain text.
    private struct PasswordReader {
        let secrets: SecretBox
        private(set) var undecryptable = 0
        private(set) var hasPlainText = false

        init(secrets: SecretBox) { self.secrets = secrets }

        mutating func read(_ obj: [String: Any]) -> String {
            if let enc = obj["passwordEnc"] as? String {
                guard let password = secrets.decrypt(enc) else {
                    undecryptable += 1
                    return ""
                }
                return password
            }
            let plain = obj["password"] as? String ?? ""
            if !plain.isEmpty { hasPlainText = true }
            return plain
        }
    }

    static func decode(_ data: Data, secrets: SecretBox) throws -> DecodeResult {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let array = root["cameras"] as? [Any] else { throw CameraCodecError.notCameraJson }
        let groups = decodeGroups(root["groups"] as? [Any])
        let groupIds = Set(groups.map(\.id))
        var cameras: [Camera] = []
        var seenIds = Set<String>()
        var passwords = PasswordReader(secrets: secrets)
        let nvrs = decodeNvrs(root["nvrs"] as? [Any], &passwords)
        for (i, element) in array.enumerated() {
            guard let obj = element as? [String: Any] else { throw CameraCodecError.notCameraJson }
            var id = obj["id"] as? String ?? ""
            if id.isEmpty || seenIds.contains(id) { id = UUID().uuidString }
            seenIds.insert(id)
            cameras.append(Camera(
                id: id,
                name: obj["name"] as? String ?? "Camera \(i + 1)",
                brand: Brand.fromId(obj["brand"] as? String),
                host: obj["host"] as? String ?? "",
                port: port(of: obj),
                username: obj["username"] as? String ?? "",
                password: passwords.read(obj),
                channel: channel(obj["channel"], default: Camera.minChannel),
                customMainUrl: obj["customMainUrl"] as? String ?? "",
                customSubUrl: obj["customSubUrl"] as? String ?? "",
                groupId: decodeGroupId(obj, knownGroupIds: groupIds),
                hiddenFromLive: obj["hiddenFromLive"] as? Bool ?? false,
                nvrId: (obj["nvr"] as? String).flatMap { id in nvrs.contains { $0.id == id } ? id : nil }
            ))
        }
        let fileVersion = int(root["version"]) ?? 1
        let saved = CameraData(cameras: cameras, groups: groups, nvrs: nvrs).normalized()
        return DecodeResult(
            data: fileVersion < nvrVersion ? saved.withNvrsFromSharedAddresses() : saved,
            undecryptablePasswords: passwords.undecryptable,
            hasPlainTextPasswords: passwords.hasPlainText,
            isOlderVersion: fileVersion < version
        )
    }

    private static func port(of obj: [String: Any]) -> Int {
        int(obj["port"]).flatMap { (1...65535).contains($0) ? $0 : nil } ?? RtspUrl.defaultPort
    }

    private static func channel(_ value: Any?, default defaultChannel: Int) -> Int {
        min(max(int(value) ?? defaultChannel, Camera.minChannel), Camera.maxChannel)
    }

    private static func decodeNvrs(_ array: [Any]?, _ passwords: inout PasswordReader) -> [Nvr] {
        var nvrs: [Nvr] = []
        for element in array ?? [] {
            guard let obj = element as? [String: Any], let id = obj["id"] as? String, !id.isEmpty,
                  !nvrs.contains(where: { $0.id == id }) else { continue }
            let brand = Brand.fromId(obj["brand"] as? String)
            let name = (obj["name"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let firstChannel = channel(obj["firstChannel"], default: Camera.minChannel)
            nvrs.append(Nvr(
                id: id,
                name: name.isEmpty ? CameraData.nextNvrName(brand: brand, nvrs: nvrs) : name,
                brand: brand,
                host: obj["host"] as? String ?? "",
                port: port(of: obj),
                username: obj["username"] as? String ?? "",
                password: passwords.read(obj),
                firstChannel: firstChannel,
                lastChannel: max(firstChannel, channel(obj["lastChannel"], default: Nvr.defaultLastChannel))
            ))
        }
        return nvrs
    }

    private static func decodeGroups(_ array: [Any]?) -> [CameraGroup] {
        guard let array else { return [] }
        var groups: [CameraGroup] = []
        var seenIds = Set<String>()
        for element in array {
            guard let obj = element as? [String: Any], let id = obj["id"] as? String, !id.isEmpty, !seenIds.contains(id) else { continue }
            seenIds.insert(id)
            let name = (obj["name"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            groups.append(CameraGroup(
                id: id,
                name: name.isEmpty ? "Group \(groups.count + 1)" : name,
                hiddenFromLive: obj["hiddenFromLive"] as? Bool ?? false
            ))
        }
        return groups
    }

    /// The camera's group if it still exists; for version 1 files, the first existing one of its groups.
    private static func decodeGroupId(_ obj: [String: Any], knownGroupIds: Set<String>) -> String? {
        if let single = obj["group"] as? String, !single.isEmpty {
            return knownGroupIds.contains(single) ? single : nil
        }
        return (obj["groups"] as? [Any])?.compactMap { $0 as? String }.first(where: knownGroupIds.contains)
    }

    /// JSON numbers arrive as NSNumber; Bool is also an NSNumber, so it is rejected explicitly.
    private static func int(_ value: Any?) -> Int? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
        return number.intValue
    }
}
