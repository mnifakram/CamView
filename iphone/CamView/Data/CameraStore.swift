import Foundation
import os

/// The saved cameras, their groups and the NVRs. Cameras are kept in display order: group by group, then the
/// cameras in no group. Saved atomically to the app's private storage, so a crash or a phone
/// running out of battery while saving cannot corrupt it.
@MainActor
final class CameraStore: ObservableObject {
    /// Everything saved. A change is published once, whatever it touches.
    @Published private(set) var data = CameraData()
    /// Passwords that could not be decrypted during the load (for example after restoring a backup
    /// on a new phone); those cameras and NVRs need their password typed again.
    @Published private(set) var lostPasswords = 0
    /// Set when saving failed, for the UI to show; cleared by the UI.
    @Published var saveError: String?

    private let fileURL: URL
    private let secrets: SecretBox
    private let log = Logger(subsystem: "com.camviewtv.ios", category: "CameraStore")

    init(fileURL: URL, secrets: SecretBox) {
        self.fileURL = fileURL
        self.secrets = secrets
        load()
    }

    /// The store of the app, in Application Support.
    static func standard() throws -> CameraStore {
        let dir = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        return CameraStore(fileURL: dir.appendingPathComponent("cameras.json"), secrets: try KeychainSecretBox())
    }

    var cameras: [Camera] { data.cameras }
    var groups: [CameraGroup] { data.groups }
    var nvrs: [Nvr] { data.nvrs }

    var liveViewCameras: [Camera] { camerasForLiveView(cameras, groups) }

    func camera(_ id: String) -> Camera? { cameras.first { $0.id == id } }

    func group(_ id: String?) -> CameraGroup? { id.flatMap { id in groups.first { $0.id == id } } }

    func nvr(_ id: String?) -> Nvr? { id.flatMap { id in nvrs.first { $0.id == id } } }

    /// The cameras of `groupId` (nil: cameras in no group), in order.
    func cameras(in groupId: String?) -> [Camera] { cameras.filter { $0.groupId == groupId } }

    /// The automatic name for a camera added to `groupId` now; "Camera N" outside a group.
    func nextCameraName(groupId: String?) -> String {
        guard let group = group(groupId) else { return "Camera \(cameras(in: nil).count + 1)" }
        return CameraNaming.nextName(groupName: group.name, existingNames: cameras(in: group.id).map(\.name))
    }

    /// Saves `camera`; a new one goes at the end of its group.
    func upsert(_ camera: Camera) {
        var list = cameras
        if let index = list.firstIndex(where: { $0.id == camera.id }) { list[index] = camera } else { list.append(camera) }
        save(list)
    }

    /// Adds `camera` right after the camera with `anchorId`, or at the end if that one is gone.
    func insert(_ camera: Camera, after anchorId: String) {
        var list = cameras
        let anchor = list.firstIndex { $0.id == anchorId }
        list.insert(camera, at: anchor.map { $0 + 1 } ?? list.count)
        save(list)
    }

    func delete(_ id: String) { save(cameras.filter { $0.id != id }) }

    func setHiddenFromLive(_ id: String, _ hidden: Bool) {
        save(cameras.map { camera in
            var copy = camera
            if camera.id == id { copy.hiddenFromLive = hidden }
            return copy
        })
    }

    /// Shows every camera and group in the live view again.
    func showAll() {
        save(
            cameras.map { var copy = $0; copy.hiddenFromLive = false; return copy },
            groups.map { var copy = $0; copy.hiddenFromLive = false; return copy }
        )
    }

    /// Moves a camera to the end of `groupId` (nil: out of every group). A camera with its
    /// automatic name takes the next automatic name of the new group.
    func move(_ id: String, toGroup groupId: String?) {
        guard var camera = camera(id) else { return }
        let target = group(groupId)
        guard camera.groupId != target?.id else { return }
        if let oldGroup = group(camera.groupId), let target,
           CameraNaming.automaticNumber(camera.name, groupName: oldGroup.name) != nil {
            camera.name = CameraNaming.nextName(groupName: target.name, existingNames: cameras(in: target.id).map(\.name))
        }
        camera.groupId = target?.id
        save(cameras.filter { $0.id != id } + [camera])
    }

    /// Moves a camera one place up (`delta` -1) or down (+1) among the cameras of its group.
    func moveInGroup(_ id: String, delta: Int) {
        guard let camera = camera(id) else { return }
        let inGroup = cameras(in: camera.groupId)
        guard let from = inGroup.firstIndex(where: { $0.id == id }), inGroup.indices.contains(from + delta) else { return }
        swap(id, inGroup[from + delta].id)
    }

    /// Exchanges the positions of two cameras of the same group, as when moving a tile onto another
    /// in the live view. Returns false, changing nothing, for cameras of different groups.
    @discardableResult
    func swap(_ idA: String, _ idB: String) -> Bool {
        var list = cameras
        guard let a = list.firstIndex(where: { $0.id == idA }), let b = list.firstIndex(where: { $0.id == idB }),
              list[a].groupId == list[b].groupId else { return false }
        if a == b { return true }
        list.swapAt(a, b)
        save(list)
        return true
    }

    @discardableResult
    func addGroup(name: String) -> CameraGroup {
        let group = CameraGroup(name: name)
        save(cameras, groups + [group])
        return group
    }

    /// Renames the group; its cameras with automatic names are renamed with it.
    func renameGroup(_ id: String, to name: String) {
        guard let group = group(id) else { return }
        save(
            cameras.map { camera in
                guard camera.groupId == id, let number = CameraNaming.automaticNumber(camera.name, groupName: group.name) else { return camera }
                var copy = camera
                copy.name = CameraNaming.name(groupName: name, number: number)
                return copy
            },
            groups.map { var copy = $0; if copy.id == id { copy.name = name }; return copy }
        )
    }

    func setGroupHidden(_ id: String, _ hidden: Bool) {
        save(cameras, groups.map { var copy = $0; if copy.id == id { copy.hiddenFromLive = hidden }; return copy })
    }

    /// Moves a group one place up (`delta` -1) or down (+1), with its cameras.
    func moveGroup(_ id: String, delta: Int) {
        var list = groups
        guard let from = list.firstIndex(where: { $0.id == id }), list.indices.contains(from + delta) else { return }
        list.insert(list.remove(at: from), at: from + delta)
        save(cameras, list)
    }

    /// Deletes the group; its cameras are kept, in no group.
    func deleteGroup(_ id: String) {
        save(
            cameras.map { var copy = $0; if copy.groupId == id { copy.groupId = nil }; return copy },
            groups.filter { $0.id != id }
        )
    }

    /// Saves `nvr` and updates its cameras; see `CameraData.saving`.
    func saveNvr(_ nvr: Nvr, shownChannels: Set<Int>, newChannelsGroup: ChannelGroup, combine: Bool) {
        write(data.saving(nvr, shownChannels: shownChannels, newChannelsGroup: newChannelsGroup, combine: combine))
    }

    /// Deletes the NVR and its cameras.
    func deleteNvr(_ id: String) { write(data.deletingNvr(id)) }

    private func load() {
        let file: Data
        do {
            file = try Data(contentsOf: fileURL)
        } catch CocoaError.fileReadNoSuchFile {
            return
        } catch {
            log.error("Could not read the camera list: \(error.localizedDescription, privacy: .public)")
            return
        }
        do {
            let result = try CameraCodec.decode(file, secrets: secrets)
            lostPasswords = result.undecryptablePasswords
            data = result.data
            if result.needsRewrite { write(result.data) }
        } catch {
            // Keep the unreadable file aside instead of overwriting it on the next save.
            log.error("Camera list is corrupt; keeping a copy and starting empty")
            let copy = fileURL.deletingLastPathComponent().appendingPathComponent("cameras.corrupt.json")
            try? FileManager.default.removeItem(at: copy)
            try? FileManager.default.copyItem(at: fileURL, to: copy)
        }
    }

    /// Saves with the cameras kept in group order and connected to their NVR, so the list, the file and the live view agree.
    private func save(_ newCameras: [Camera], _ newGroups: [CameraGroup]? = nil) {
        write(CameraData(cameras: newCameras, groups: newGroups ?? groups, nvrs: nvrs).normalized())
    }

    private func write(_ newData: CameraData) {
        do {
            let file = try CameraCodec.encode(newData, secrets: secrets)
            try file.write(to: fileURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            data = newData
        } catch {
            log.error("Could not save the camera list: \(error.localizedDescription, privacy: .public)")
            saveError = "The change could not be saved: \(error.localizedDescription)"
        }
    }
}
