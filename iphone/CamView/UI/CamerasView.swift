import SwiftUI

/// The NVRs, then the saved cameras, group by group: add, edit, order, group and show or hide them.
struct CamerasView: View {
    @ObservedObject var store: CameraStore
    @Environment(\.dismiss) private var dismiss

    @State private var editing: CameraEditView.Mode?
    @State private var editingNvr: NvrEditView.Mode?
    @State private var groupNamePrompt: GroupNamePrompt?
    @State private var groupName = ""
    @State private var pendingDelete: PendingDelete?
    @State private var movingToGroup: Camera?

    private struct GroupNamePrompt: Identifiable {
        /// nil: a new group.
        let group: CameraGroup?
        var id: String { group?.id ?? "new" }
    }

    private enum PendingDelete: Identifiable {
        case camera(Camera)
        case group(CameraGroup)

        var id: String {
            switch self {
            case .camera(let camera): "camera-\(camera.id)"
            case .group(let group): "group-\(group.id)"
            }
        }
    }

    var body: some View {
        NavigationStack {
            List {
                if store.lostPasswords > 0 {
                    Section {
                        Label("\(store.lostPasswords) saved password\(store.lostPasswords == 1 ? "" : "s") could not be read on this phone. Edit those cameras or NVRs and type the password again.", systemImage: "key.slash")
                            .font(.footnote)
                    }
                }
                if store.cameras.isEmpty && store.groups.isEmpty && store.nvrs.isEmpty {
                    Section {
                        Text("Add an NVR to get all of its cameras at once. For single cameras, start with a group, such as Administration or Warehouse. They are named after the group: Administration 1, Administration 2…")
                            .foregroundStyle(.secondary)
                        Button { editingNvr = .add(groupId: nil) } label: { Label("Add NVR", systemImage: "plus") }
                    }
                }
                if !store.nvrs.isEmpty {
                    Section("NVRs") {
                        ForEach(store.nvrs) { nvrRow($0) }
                        Button { editingNvr = .add(groupId: nil) } label: { Label("Add NVR", systemImage: "plus") }
                    }
                }
                ForEach(Array(store.groups.enumerated()), id: \.element.id) { position, group in
                    groupSection(group, position: position)
                }
                let ungrouped = store.cameras(in: nil)
                if !ungrouped.isEmpty || store.groups.isEmpty {
                    Section {
                        ForEach(ungrouped) { cameraRow($0, groupHidden: false) }
                        Button { editing = .add(groupId: nil) } label: { Label("Add camera", systemImage: "plus") }
                    } header: {
                        Text(store.groups.isEmpty ? "Cameras" : "Not in a group")
                    }
                }
            }
            .navigationTitle("Cameras")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } }
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        Button { editingNvr = .add(groupId: nil) } label: { Label("Add NVR", systemImage: "server.rack") }
                        Button { startGroupPrompt(nil) } label: { Label("Add group", systemImage: "folder.badge.plus") }
                        Button { editing = .add(groupId: store.groups.last?.id) } label: { Label("Add camera", systemImage: "video.badge.plus") }
                    } label: {
                        Image(systemName: "plus")
                    }
                    .accessibilityLabel("Add")
                }
            }
            .sheet(item: $editing) { mode in CameraEditView(store: store, mode: mode) }
            .sheet(item: $editingNvr) { mode in NvrEditView(store: store, mode: mode) }
            .alert(groupNamePrompt?.group == nil ? "New group" : "Rename group", isPresented: Binding(get: { groupNamePrompt != nil }, set: { if !$0 { groupNamePrompt = nil } })) {
                TextField("Administration", text: $groupName)
                    .textInputAutocapitalization(.words)
                Button("Cancel", role: .cancel) {}
                Button("Save") { saveGroupName() }
            }
            .confirmationDialog(deleteTitle, isPresented: Binding(get: { pendingDelete != nil }, set: { if !$0 { pendingDelete = nil } }), titleVisibility: .visible) {
                Button("Delete", role: .destructive, action: confirmDelete)
                Button("Cancel", role: .cancel) {}
            }
            .confirmationDialog(movingToGroup.map { "Move \($0.name) to" } ?? "", isPresented: Binding(get: { movingToGroup != nil }, set: { if !$0 { movingToGroup = nil } }), titleVisibility: .visible) {
                if let camera = movingToGroup {
                    ForEach(store.groups.filter { $0.id != camera.groupId }) { group in
                        Button(group.name) { store.move(camera.id, toGroup: group.id) }
                    }
                    if camera.groupId != nil {
                        Button("Not in a group") { store.move(camera.id, toGroup: nil) }
                    }
                }
                Button("Cancel", role: .cancel) {}
            }
        }
    }

    // MARK: - Rows

    /// An NVR: its row opens the form with its address, login and channels.
    private func nvrRow(_ nvr: Nvr) -> some View {
        let cameras = store.data.cameras(ofNvr: nvr.id)
        let shown = cameras.filter { !$0.hiddenFromLive }.count
        return Button { editingNvr = .edit(nvr) } label: {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(nvr.name).foregroundStyle(.primary)
                    Text("\(nvr.brand.shortLabel) · \(nvr.address) · \(cameras.count) camera\(cameras.count == 1 ? "" : "s"), \(shown) shown")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                Spacer()
                Image(systemName: "chevron.forward").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private func groupSection(_ group: CameraGroup, position: Int) -> some View {
        Section {
            let cameras = store.cameras(in: group.id)
            if cameras.isEmpty {
                Text("No cameras yet").foregroundStyle(.secondary)
            }
            ForEach(cameras) { cameraRow($0, groupHidden: group.hiddenFromLive) }
            Button { editing = .add(groupId: group.id) } label: { Label("Add camera to \(group.name)", systemImage: "plus") }
        } header: {
            HStack {
                Text(group.name)
                if group.hiddenFromLive { Text("· hidden from live view").textCase(nil) }
                Spacer()
                liveToggle(isShown: !group.hiddenFromLive, name: group.name) { store.setGroupHidden(group.id, !$0) }
                Menu {
                    Button { editingNvr = .add(groupId: group.id) } label: { Label("Add the cameras of an NVR", systemImage: "server.rack") }
                    Button { startGroupPrompt(group) } label: { Label("Rename", systemImage: "pencil") }
                    if position > 0 {
                        Button { store.moveGroup(group.id, delta: -1) } label: { Label("Move group up", systemImage: "arrow.up") }
                    }
                    if position < store.groups.count - 1 {
                        Button { store.moveGroup(group.id, delta: 1) } label: { Label("Move group down", systemImage: "arrow.down") }
                    }
                    Button(role: .destructive) { pendingDelete = .group(group) } label: { Label("Delete group", systemImage: "trash") }
                } label: {
                    Image(systemName: "ellipsis.circle").font(.body).frame(width: 36, height: 36)
                }
                .accessibilityLabel("\(group.name) options")
            }
        }
    }

    private func cameraRow(_ camera: Camera, groupHidden: Bool) -> some View {
        let inGroup = store.cameras(in: camera.groupId)
        let position = inGroup.firstIndex { $0.id == camera.id } ?? 0
        return HStack {
            Button { editing = .edit(camera) } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Text(camera.name).foregroundStyle(.primary)
                    Text(camera.addressDetail + (camera.hiddenFromLive && !groupHidden ? " · hidden" : ""))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            liveToggle(isShown: !camera.hiddenFromLive, name: camera.name) { store.setHiddenFromLive(camera.id, !$0) }
                .opacity(groupHidden ? 0.4 : 1)
        }
        .swipeActions(edge: .trailing) {
            Button(role: .destructive) { pendingDelete = .camera(camera) } label: { Label("Delete", systemImage: "trash") }
        }
        .contextMenu {
            Button { editing = .edit(camera) } label: { Label("Edit", systemImage: "pencil") }
            if camera.nvrId == nil && camera.usesChannel && camera.channel < Camera.maxChannel {
                Button { copyToNextChannel(camera) } label: {
                    Label("Copy to channel \(camera.channel + 1) (same address and login)", systemImage: "plus.square.on.square")
                }
            }
            if position > 0 {
                Button { store.moveInGroup(camera.id, delta: -1) } label: { Label("Move up", systemImage: "arrow.up") }
            }
            if position < inGroup.count - 1 {
                Button { store.moveInGroup(camera.id, delta: 1) } label: { Label("Move down", systemImage: "arrow.down") }
            }
            if !store.groups.isEmpty {
                Button { movingToGroup = camera } label: { Label("Move to another group", systemImage: "folder") }
            }
            Button(role: .destructive) { pendingDelete = .camera(camera) } label: { Label("Delete", systemImage: "trash") }
        }
    }

    private func liveToggle(isShown: Bool, name: String, set: @escaping (Bool) -> Void) -> some View {
        Button { set(!isShown) } label: {
            Image(systemName: isShown ? "eye" : "eye.slash")
                .foregroundStyle(isShown ? Color.accentColor : .secondary)
                .frame(width: 36, height: 36)
        }
        .buttonStyle(.borderless)
        .accessibilityLabel("\(name) in the live view")
        .accessibilityValue(isShown ? "Shown" : "Hidden")
    }

    // MARK: - Actions

    private func copyToNextChannel(_ camera: Camera) {
        let name: String
        if let group = store.group(camera.groupId) {
            name = CameraNaming.nextName(groupName: group.name, existingNames: store.cameras(in: group.id).map(\.name))
        } else {
            name = "Channel \(camera.channel + 1)"
        }
        if let copy = camera.forNextChannel(name: name) {
            store.insert(copy, after: camera.id)
        }
    }

    private func startGroupPrompt(_ group: CameraGroup?) {
        groupName = group?.name ?? ""
        groupNamePrompt = GroupNamePrompt(group: group)
    }

    private func saveGroupName() {
        let name = groupName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, let prompt = groupNamePrompt else { return }
        if let group = prompt.group {
            store.renameGroup(group.id, to: name)
        } else {
            store.addGroup(name: name)
        }
    }

    private var deleteTitle: String {
        switch pendingDelete {
        case .camera(let camera): "Delete \(camera.name)?"
        case .group(let group):
            store.cameras(in: group.id).isEmpty ? "Delete the group \(group.name)?" : "Delete the group \(group.name)? Its cameras are kept, under Not in a group."
        case nil: ""
        }
    }

    private func confirmDelete() {
        switch pendingDelete {
        case .camera(let camera): store.delete(camera.id)
        case .group(let group): store.deleteGroup(group.id)
        case nil: break
        }
    }
}
