import Foundation

/// A configured camera (or one channel of an NVR).
///
/// For a brand preset the stream URLs are derived from `host`, `port` and `channel`.
/// `customMainUrl` / `customSubUrl` override the preset when set, and are the only source for
/// `Brand.custom`. Custom URLs are stored without credentials; `username` and `password` are
/// injected when the URL is played.
struct Camera: Identifiable, Equatable, Sendable {
    static let minChannel = 1
    static let maxChannel = 64

    var id: String = UUID().uuidString
    var name: String
    var brand: Brand
    var host: String = ""
    var port: Int = RtspUrl.defaultPort
    var username: String = ""
    var password: String = ""
    var channel: Int = 1
    var customMainUrl: String = ""
    var customSubUrl: String = ""
    /// Id of the `CameraGroup` this camera belongs to, or nil when it is in no group.
    var groupId: String?
    /// Left out of the live view (still saved, and shown again on request).
    var hiddenFromLive: Bool = false
    /// Id of the `Nvr` this camera is a channel of, or nil for a camera set up on its own. The
    /// address and login of an NVR channel are copies of the NVR's, kept up to date by `CameraData`.
    var nvrId: String?

    /// Playable URL with credentials, or nil if this stream is not configured.
    func streamUrl(_ kind: StreamKind) -> String? {
        let custom = (kind == .main ? customMainUrl : customSubUrl).trimmingCharacters(in: .whitespacesAndNewlines)
        if !custom.isEmpty { return RtspUrl.withCredentials(custom, username: username, password: password) }
        guard let path = brand.streamPath(kind, channel: channel) else { return nil }
        let trimmedHost = host.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmedHost.isEmpty { return nil }
        return RtspUrl.build(host: trimmedHost, port: port, pathAndQuery: path, username: username, password: password)
    }

    func hasStream(_ kind: StreamKind) -> Bool { streamUrl(kind) != nil }

    /// The stream to actually play when `preferred` is wanted: falls back to the other stream when
    /// only one is configured (custom cameras often have a single URL).
    func resolveStream(_ preferred: StreamKind) -> StreamKind? {
        if hasStream(preferred) { return preferred }
        return hasStream(preferred.other) ? preferred.other : nil
    }

    /// True when the stream is an NVR or camera channel from a brand preset, not a custom URL.
    var usesChannel: Bool {
        brand != .custom && customMainUrl.isBlank && customSubUrl.isBlank
    }

    /// A new camera on the next channel of the same device, with the same login, for adding the
    /// cameras of a device one after another. Nil when the stream does not depend on the channel
    /// (custom URLs), when this is already the last channel, and for the channels of an `Nvr`, which
    /// are added on the NVR itself.
    func forNextChannel(name: String) -> Camera? {
        guard nvrId == nil, usesChannel, channel < Camera.maxChannel else { return nil }
        var copy = self
        copy.id = UUID().uuidString
        copy.name = name
        copy.channel = channel + 1
        return copy
    }

    /// Brand, address and channel, without credentials: "Reolink · 192.168.1.10 · channel 3".
    var addressDetail: String {
        let address: String
        if brand == .custom || !customMainUrl.isBlank {
            address = streamUrl(.main).map { RtspUrl.parse($0).url } ?? customMainUrl
        } else if port == RtspUrl.defaultPort {
            address = host
        } else {
            address = "\(host):\(port)"
        }
        return brand == .custom ? "\(brand.shortLabel) · \(address)" : "\(brand.shortLabel) · \(address) · channel \(channel)"
    }
}

/// A named set of cameras, such as "Administration". Every camera belongs to at most one group;
/// groups give the order of the camera list and of the live view.
struct CameraGroup: Identifiable, Equatable, Sendable {
    var id: String = UUID().uuidString
    var name: String
    /// Hides all of the group's cameras from the live view, whatever their own setting.
    var hiddenFromLive: Bool = false
}

/// The cameras in display order: group by group, in group order, keeping the saved order inside a
/// group, then the cameras that are in no group (or in a group that no longer exists).
func orderByGroup(_ cameras: [Camera], _ groups: [CameraGroup]) -> [Camera] {
    let known = Set(groups.map(\.id))
    let byGroup = Dictionary(grouping: cameras) { camera in camera.groupId.flatMap { known.contains($0) ? $0 : nil } }
    return groups.flatMap { byGroup[$0.id] ?? [] } + (byGroup[nil] ?? [])
}

/// The cameras the live view shows, in display order: shown cameras whose group is shown too.
func camerasForLiveView(_ cameras: [Camera], _ groups: [CameraGroup]) -> [Camera] {
    let hiddenGroups = Set(groups.filter(\.hiddenFromLive).map(\.id))
    return orderByGroup(cameras, groups).filter { camera in
        !camera.hiddenFromLive && !(camera.groupId.map(hiddenGroups.contains) ?? false)
    }
}

/// Automatic camera names: the group name and a number, "Administration 1", "Administration 2".
/// A camera keeps following its group (renamed with it, renumbered when moved) for as long as it
/// has its automatic name; a name the user typed is never changed.
enum CameraNaming {
    private static let maxDigits = 6

    /// The number in `name` when it is an automatic name for `groupName`, or nil.
    static func automaticNumber(_ name: String, groupName: String) -> Int? {
        let prefix = "\(groupName) "
        guard name.hasPrefix(prefix) else { return nil }
        let digits = name.dropFirst(prefix.count)
        guard !digits.isEmpty, digits.count <= maxDigits, digits.allSatisfy(\.isASCIIDigit), !digits.hasPrefix("0") else { return nil }
        return Int(digits)
    }

    /// The next automatic name in a group whose cameras are named `existingNames`: one above the highest.
    static func nextName(groupName: String, existingNames: [String]) -> String {
        let highest = existingNames.compactMap { automaticNumber($0, groupName: groupName) }.max() ?? 0
        return name(groupName: groupName, number: highest + 1)
    }

    static func name(groupName: String, number: Int) -> String { "\(groupName) \(number)" }
}

extension String {
    var isBlank: Bool { trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
}
