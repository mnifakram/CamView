import Foundation

/// A recorder whose channels are cameras. Its address and login are entered once: every camera with
/// this NVR's id in `Camera.nvrId` takes them from here (see `CameraData.normalized`).
struct Nvr: Identifiable, Equatable, Sendable {
    static let defaultLastChannel = 8

    var id: String = UUID().uuidString
    var name: String
    /// A preset brand: the channels of `Brand.custom` could not be told apart.
    var brand: Brand
    var host: String
    var port: Int = RtspUrl.defaultPort
    var username: String = ""
    var password: String = ""
    var firstChannel: Int = Camera.minChannel
    var lastChannel: Int = Nvr.defaultLastChannel

    var channels: ClosedRange<Int> { firstChannel...max(firstChannel, lastChannel) }

    /// "192.168.1.10", with the port when it is not the usual one.
    var address: String { port == RtspUrl.defaultPort ? host : "\(host):\(port)" }

    /// A playable camera for one channel of this NVR.
    func camera(channel: Int, name: String? = nil, groupId: String? = nil) -> Camera {
        connect(Camera(name: name ?? self.name, brand: brand, channel: channel, groupId: groupId))
    }

    /// `camera` as a channel of this NVR, with the NVR's address and login.
    func connect(_ camera: Camera) -> Camera {
        var copy = camera
        copy.nvrId = id
        copy.brand = brand
        copy.host = host
        copy.port = port
        copy.username = username
        copy.password = password
        return copy
    }

    /// True when both are the same recorder: the same brand, address and port, whatever the login.
    func isSameDevice(brand: Brand, host: String, port: Int) -> Bool {
        self.brand == brand && self.port == port && Self.normalizedHost(self.host) == Self.normalizedHost(host)
    }

    static func normalizedHost(_ host: String) -> String {
        host.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }
}

/// Where the cameras of channels added to an NVR go.
enum ChannelGroup: Hashable, Sendable {
    case none
    case existing(String)
    /// A new group with the NVR's name, created only when a channel is added.
    case namedAfterNvr
}

/// Everything the app saves about cameras. Changes return a new value, so a change that touches
/// cameras, groups and NVRs together is saved in one piece.
struct CameraData: Equatable, Sendable {
    var cameras: [Camera] = []
    var groups: [CameraGroup] = []
    var nvrs: [Nvr] = []

    func cameras(ofNvr nvrId: String) -> [Camera] { cameras.filter { $0.nvrId == nvrId } }

    /// Cameras in display order, with every NVR channel carrying its NVR's address and login, and
    /// every NVR's channel range holding all of its cameras.
    func normalized() -> CameraData {
        let connected = cameras.map { camera -> Camera in
            guard let nvrId = camera.nvrId else { return camera }
            if let nvr = nvrs.first(where: { $0.id == nvrId }) { return nvr.connect(camera) }
            var single = camera
            single.nvrId = nil
            return single
        }
        let widened = nvrs.map { nvr -> Nvr in
            let used = connected.filter { $0.nvrId == nvr.id }.map(\.channel)
            var copy = nvr
            copy.firstChannel = min(nvr.firstChannel, used.min() ?? nvr.firstChannel)
            copy.lastChannel = max(nvr.lastChannel, used.max() ?? nvr.lastChannel)
            return copy
        }
        return CameraData(cameras: orderByGroup(connected, groups), groups: groups, nvrs: widened)
    }

    /// True when other NVRs or single cameras were set up with the same address as `nvr`.
    func hasOthers(onDeviceOf nvr: Nvr) -> Bool {
        nvrs.contains { isOtherEntry($0, of: nvr) } || cameras.contains { isSingleCamera($0, on: nvr) }
    }

    private func isOtherEntry(_ other: Nvr, of nvr: Nvr) -> Bool {
        other.id != nvr.id && other.isSameDevice(brand: nvr.brand, host: nvr.host, port: nvr.port)
    }

    private func isSingleCamera(_ camera: Camera, on nvr: Nvr) -> Bool {
        camera.nvrId == nil && camera.usesChannel && nvr.isSameDevice(brand: camera.brand, host: camera.host, port: camera.port)
    }

    /// The cameras deleted when `nvr` is saved with its present channel range.
    func camerasOutsideRange(of nvr: Nvr) -> [Camera] {
        cameras(ofNvr: nvr.id).filter { !nvr.channels.contains($0.channel) }
    }

    /// Saves `nvr`, new or changed, and makes its cameras match its channel range and `shownChannels`:
    ///
    /// - a camera outside the range is deleted;
    /// - a camera on a channel that is off is hidden from the live view, keeping its name and place;
    /// - a channel that is on and has no camera yet gets one, in `newChannelsGroup`.
    ///
    /// With `combine`, the other entries of the same device (see `hasOthers`) become part of this
    /// NVR, keeping their names, groups and shown or hidden state.
    func saving(_ nvr: Nvr, shownChannels: Set<Int>, newChannelsGroup: ChannelGroup, combine: Bool) -> CameraData {
        let combinedNvrs = Set(combine ? nvrs.filter { isOtherEntry($0, of: nvr) }.map(\.id) : [])
        let shownNow = Set(cameras(ofNvr: nvr.id).filter { !$0.hiddenFromLive }.map(\.channel))
        let kept = cameras.compactMap { camera -> Camera? in
            var copy = camera
            if camera.nvrId == nvr.id {
                if !nvr.channels.contains(camera.channel) { return nil }
                if !shownChannels.contains(camera.channel) {
                    copy.hiddenFromLive = true
                } else if !shownNow.contains(camera.channel) {
                    copy.hiddenFromLive = false
                }
            } else if camera.nvrId.map(combinedNvrs.contains) ?? (combine && isSingleCamera(camera, on: nvr)) {
                copy.nvrId = nvr.id
            }
            return copy
        }
        let present = Set(kept.filter { $0.nvrId == nvr.id }.map(\.channel))
        let missing = nvr.channels.filter { shownChannels.contains($0) && !present.contains($0) }

        var newGroups = groups
        let target: CameraGroup?
        switch newChannelsGroup {
        case .none: target = nil
        case .existing(let id): target = groups.first { $0.id == id }
        case .namedAfterNvr:
            target = missing.isEmpty ? nil : CameraGroup(name: nvr.name)
            if let target { newGroups.append(target) }
        }
        let names = channelNames(missing, nvr: nvr, group: target, existingNames: kept.filter { $0.groupId == target?.id }.map(\.name))
        let added = zip(missing, names).map { nvr.camera(channel: $0, name: $1, groupId: target?.id) }

        var newNvrs = nvrs.filter { !combinedNvrs.contains($0.id) }
        if let index = newNvrs.firstIndex(where: { $0.id == nvr.id }) { newNvrs[index] = nvr } else { newNvrs.append(nvr) }
        return CameraData(cameras: kept + added, groups: newGroups, nvrs: newNvrs).normalized()
    }

    /// Names for cameras added on `channels`. In a group they are the group's automatic names,
    /// numbered like the channels unless one of those numbers is taken.
    private func channelNames(_ channels: [Int], nvr: Nvr, group: CameraGroup?, existingNames: [String]) -> [String] {
        guard let group else { return channels.map { "\(nvr.name) \($0)" } }
        let taken = existingNames.compactMap { CameraNaming.automaticNumber($0, groupName: group.name) }
        if !channels.contains(where: taken.contains) {
            return channels.map { CameraNaming.name(groupName: group.name, number: $0) }
        }
        let offset = taken.max() ?? 0
        return channels.indices.map { CameraNaming.name(groupName: group.name, number: offset + $0 + 1) }
    }

    /// Deletes the NVR and its cameras.
    func deletingNvr(_ id: String) -> CameraData {
        CameraData(cameras: cameras.filter { $0.nvrId != id }, groups: groups, nvrs: nvrs.filter { $0.id != id })
    }

    /// Turns single cameras that share a brand, address, port and login into the channels of an NVR,
    /// for camera lists saved before NVRs existed. Cameras with a custom URL stay as they are,
    /// because their address is part of that URL.
    func withNvrsFromSharedAddresses() -> CameraData {
        struct Connection: Hashable {
            let brand: Brand, host: String, port: Int, username: String, password: String
        }
        var order: [Connection] = []
        var shared: [Connection: [Camera]] = [:]
        for camera in cameras where camera.nvrId == nil && camera.usesChannel && !camera.host.isBlank {
            let connection = Connection(brand: camera.brand, host: Nvr.normalizedHost(camera.host), port: camera.port,
                                        username: camera.username, password: camera.password)
            if shared[connection] == nil { order.append(connection) }
            shared[connection, default: []].append(camera)
        }

        var result = self
        for connection in order {
            guard let members = shared[connection], let first = members.first else { continue }
            let channels = Set(members.map(\.channel))
            guard let lowest = channels.min(), let highest = channels.max(), channels.count > 1 else { continue }
            let nvr = Nvr(
                name: Self.nextNvrName(brand: connection.brand, nvrs: result.nvrs),
                brand: connection.brand,
                host: first.host.trimmingCharacters(in: .whitespacesAndNewlines),
                port: connection.port,
                username: connection.username,
                password: connection.password,
                firstChannel: lowest,
                lastChannel: highest
            )
            result.nvrs.append(nvr)
            let ids = Set(members.map(\.id))
            for index in result.cameras.indices where ids.contains(result.cameras[index].id) {
                result.cameras[index].nvrId = nvr.id
            }
        }
        return result.normalized()
    }

    /// "Reolink NVR", then "Reolink NVR 2" and so on.
    static func nextNvrName(brand: Brand, nvrs: [Nvr]) -> String {
        let base = "\(brand.shortLabel) NVR"
        let taken = Set(nvrs.map(\.name))
        if !taken.contains(base) { return base }
        var number = 2
        while taken.contains("\(base) \(number)") { number += 1 }
        return "\(base) \(number)"
    }
}
