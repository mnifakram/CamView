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

/// Serializes the camera list and the camera groups to JSON, in the same format as the Android TV
/// app. The list order is the order inside each group.
///
/// Version 1 let a camera be in several groups (`groups`); it is read as being in the first of them
/// that still exists. Version 2 stores one `group`.
///
/// Passwords are stored encrypted (`passwordEnc`). A plain `password` field is also accepted on
/// load, so a hand-written camera file can be imported; the store re-saves it encrypted.
enum CameraCodec {
    static let version = 2

    struct DecodeResult {
        let cameras: [Camera]
        let groups: [CameraGroup]
        let undecryptablePasswords: Int
        /// True when some passwords were stored in plain text and should be re-saved encrypted.
        let hasPlainTextPasswords: Bool
        /// True when the file was written by an older version and should be re-saved in this one.
        let isOlderVersion: Bool
    }

    static func encode(cameras: [Camera], groups: [CameraGroup], secrets: SecretBox) throws -> Data {
        var cameraArray: [[String: Any]] = []
        for camera in cameras {
            var obj: [String: Any] = [
                "id": camera.id,
                "name": camera.name,
                "brand": camera.brand.rawValue,
                "host": camera.host,
                "port": camera.port,
                "username": camera.username,
                "channel": camera.channel,
                "customMainUrl": camera.customMainUrl,
                "customSubUrl": camera.customSubUrl,
                "hiddenFromLive": camera.hiddenFromLive,
            ]
            if let group = camera.groupId { obj["group"] = group }
            if !camera.password.isEmpty { obj["passwordEnc"] = try secrets.encrypt(camera.password) }
            cameraArray.append(obj)
        }
        let groupArray: [[String: Any]] = groups.map { ["id": $0.id, "name": $0.name, "hiddenFromLive": $0.hiddenFromLive] }
        let root: [String: Any] = ["version": version, "groups": groupArray, "cameras": cameraArray]
        return try JSONSerialization.data(withJSONObject: root, options: [.prettyPrinted, .sortedKeys])
    }

    static func decode(_ data: Data, secrets: SecretBox) throws -> DecodeResult {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let array = root["cameras"] as? [Any] else { throw CameraCodecError.notCameraJson }
        let groups = decodeGroups(root["groups"] as? [Any])
        let groupIds = Set(groups.map(\.id))
        var cameras: [Camera] = []
        var seenIds = Set<String>()
        var undecryptable = 0
        var plainText = false
        for (i, element) in array.enumerated() {
            guard let obj = element as? [String: Any] else { throw CameraCodecError.notCameraJson }
            var password = ""
            if let enc = obj["passwordEnc"] as? String {
                if let decrypted = secrets.decrypt(enc) { password = decrypted } else { undecryptable += 1 }
            } else if let plain = obj["password"] as? String, !plain.isEmpty {
                password = plain
                plainText = true
            }
            var id = obj["id"] as? String ?? ""
            if id.isEmpty || seenIds.contains(id) { id = UUID().uuidString }
            seenIds.insert(id)
            let port = int(obj["port"]).flatMap { (1...65535).contains($0) ? $0 : nil } ?? RtspUrl.defaultPort
            let channel = min(max(int(obj["channel"]) ?? 1, Camera.minChannel), Camera.maxChannel)
            cameras.append(Camera(
                id: id,
                name: obj["name"] as? String ?? "Camera \(i + 1)",
                brand: Brand.fromId(obj["brand"] as? String),
                host: obj["host"] as? String ?? "",
                port: port,
                username: obj["username"] as? String ?? "",
                password: password,
                channel: channel,
                customMainUrl: obj["customMainUrl"] as? String ?? "",
                customSubUrl: obj["customSubUrl"] as? String ?? "",
                groupId: decodeGroupId(obj, knownGroupIds: groupIds),
                hiddenFromLive: obj["hiddenFromLive"] as? Bool ?? false
            ))
        }
        return DecodeResult(
            cameras: cameras,
            groups: groups,
            undecryptablePasswords: undecryptable,
            hasPlainTextPasswords: plainText,
            isOlderVersion: (int(root["version"]) ?? 1) < version
        )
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
