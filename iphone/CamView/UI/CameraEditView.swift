import SwiftUI

/// Adds or edits one camera, with a preview of its streams before saving. A channel of an NVR only has
/// its name, group and channel here: its address and login are edited on the NVR.
struct CameraEditView: View {
    enum Mode: Identifiable {
        case add(groupId: String?)
        case edit(Camera)

        var id: String {
            switch self {
            case .add(let groupId): "add-\(groupId ?? "")"
            case .edit(let camera): "edit-\(camera.id)"
            }
        }
    }

    @ObservedObject var store: CameraStore
    let mode: Mode

    @EnvironmentObject private var settings: AppSettings
    @Environment(\.dismiss) private var dismiss

    @State private var camera: Camera
    @State private var portText: String
    @State private var hostIsName: Bool
    @State private var attemptedSave = false
    @State private var preview: CameraPlayer?
    @State private var editedNvr: Nvr?
    /// The automatic name this camera started with; it follows the group while unchanged.
    private let automaticName: String?

    init(store: CameraStore, mode: Mode) {
        self.store = store
        self.mode = mode
        var initial: Camera
        switch mode {
        case .add(let groupId):
            let name = store.nextCameraName(groupId: groupId)
            initial = Camera(name: name, brand: .reolink, groupId: groupId)
            automaticName = name
        case .edit(let camera):
            initial = camera
            automaticName = nil
        }
        _camera = State(initialValue: initial)
        _portText = State(initialValue: String(initial.port))
        _hostIsName = State(initialValue: HostAddress.needsLetters(initial.host))
    }

    private var isNew: Bool {
        if case .add = mode { return true }
        return false
    }

    var body: some View {
        NavigationStack {
            Form {
                previewSection
                Section {
                    TextField("Name", text: $camera.name)
                        .textInputAutocapitalization(.words)
                    if nvr == nil {
                        Picker("Brand", selection: $camera.brand) {
                            ForEach(Brand.allCases) { Text($0.label).tag($0) }
                        }
                    }
                    if !store.groups.isEmpty {
                        Picker("Group", selection: groupBinding) {
                            Text("Not in a group").tag(String?.none)
                            ForEach(store.groups) { Text($0.name).tag(Optional($0.id)) }
                        }
                    }
                } footer: {
                    if nvr == nil { Text(camera.brand.help) }
                }
                if let nvr {
                    nvrSection(nvr)
                } else {
                    connectionSections
                }
            }
            .navigationTitle(isNew ? (store.group(camera.groupId).map { "Add camera to \($0.name)" } ?? "Add camera") : "Edit camera")
            .navigationBarTitleDisplayMode(.inline)
            .scrollDismissesKeyboard(.interactively)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Save", action: save).fontWeight(.semibold) }
                KeyboardDoneButton()
            }
            .onChange(of: camera.customMainUrl) { moveCredentialsOut(of: \.customMainUrl, $0) }
            .onChange(of: camera.customSubUrl) { moveCredentialsOut(of: \.customSubUrl, $0) }
            .sheet(item: $editedNvr, onDismiss: reloadConnection) { NvrEditView(store: store, mode: .edit($0)) }
            .onDisappear { preview?.release() }
        }
    }

    /// The NVR this camera is a channel of.
    private var nvr: Nvr? { store.nvr(camera.nvrId) }

    private func nvrSection(_ nvr: Nvr) -> some View {
        Section {
            Button { openNvr(nvr) } label: {
                LabeledContent("Channel of") {
                    HStack(spacing: 6) {
                        VStack(alignment: .trailing, spacing: 2) {
                            Text(nvr.name)
                            Text(nvr.address).font(.caption)
                        }
                        Image(systemName: "chevron.forward").font(.caption.weight(.semibold))
                    }
                }
            }
            .foregroundStyle(.primary)
            .accessibilityLabel("Channel of \(nvr.name), \(nvr.address)")
            .accessibilityHint("Opens the NVR")
            channelStepper
        } footer: {
            Text("Its address and login are set on the NVR, for all channels at once.")
        }
    }

    private var channelStepper: some View {
        Stepper(value: $camera.channel, in: Camera.minChannel...Camera.maxChannel) {
            LabeledContent("Channel", value: String(camera.channel))
        }
    }

    @ViewBuilder
    private var connectionSections: some View {
        if camera.brand != .custom {
            Section {
                HostFields(host: $camera.host, isName: $hostIsName)
                PortField(text: $portText)
                channelStepper
            } header: {
                Text("IP address or host name")
            } footer: {
                if let error = hostError ?? portError { Text(error).foregroundStyle(.red) }
            }
        }
        LoginSection(username: $camera.username, password: $camera.password)
        Section {
            urlField(camera.brand == .custom ? "Main stream URL" : "Custom main stream URL (optional)", text: $camera.customMainUrl)
            urlField(camera.brand == .custom ? "Sub stream URL (optional)" : "Custom sub stream URL (optional)", text: $camera.customSubUrl)
        } header: {
            Text(camera.brand == .custom ? "Stream URLs" : "Advanced")
        } footer: {
            VStack(alignment: .leading, spacing: 4) {
                if let error = urlError { Text(error).foregroundStyle(.red) }
                if camera.brand != .custom { Text("A custom URL overrides the preset.") }
                Text("Main: \(resolved(.main))\nSub: \(resolved(.sub))").font(.caption.monospaced())
            }
        }
    }

    private func openNvr(_ nvr: Nvr) {
        preview?.release()
        preview = nil
        editedNvr = nvr
    }

    /// Takes over what the NVR form changed. That form can also delete this camera.
    private func reloadConnection() {
        guard let saved = store.cameras.first(where: { $0.id == camera.id }) else { return dismiss() }
        var updated = saved
        updated.name = camera.name
        updated.channel = camera.channel
        updated.groupId = camera.groupId
        camera = updated
        portText = String(updated.port)
        hostIsName = HostAddress.needsLetters(updated.host)
    }

    // MARK: - Preview

    private var previewSection: some View {
        Section {
            StreamPreview(player: preview, hint: "Choose a test button to preview the stream here.")
            HStack {
                Button("Test main stream") { test(.main) }.disabled(!camera.hasStream(.main))
                Spacer()
                Button("Test sub stream") { test(.sub) }.disabled(!camera.hasStream(.sub))
            }
            .buttonStyle(.borderless)
        }
    }

    private func test(_ kind: StreamKind) {
        preview?.release()
        let player = CameraPlayer(
            camera: editedCamera,
            stream: kind,
            options: PlaybackOptions(quality: settings.quality, forceTcp: settings.forceTcp, withAudio: false, scaleMode: .fit)
        )
        preview = player
        player.start()
    }

    // MARK: - Fields

    private var groupBinding: Binding<String?> {
        Binding(
            get: { camera.groupId },
            set: { newGroup in
                if let automaticName, camera.name == automaticName || camera.name.isBlank {
                    let name = store.group(newGroup).map {
                        CameraNaming.nextName(groupName: $0.name, existingNames: store.cameras(in: $0.id).map(\.name))
                    } ?? "Camera \(store.cameras(in: nil).count + 1)"
                    camera.name = name
                }
                camera.groupId = newGroup
            }
        )
    }

    private func urlField(_ title: String, text: Binding<String>) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title).font(.caption).foregroundStyle(.secondary)
            TextField(title, text: text, prompt: Text("rtsp://192.168.1.64:554/live"))
                .keyboardType(.URL)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
        }
    }

    /// Credentials pasted inside a URL go to the login fields, so they are stored encrypted.
    private func moveCredentialsOut(of field: WritableKeyPath<Camera, String>, _ value: String) {
        let parsed = RtspUrl.parse(value)
        guard !parsed.username.isEmpty || !parsed.password.isEmpty else { return }
        camera[keyPath: field] = parsed.url
        if !parsed.username.isEmpty { camera.username = parsed.username }
        if !parsed.password.isEmpty { camera.password = parsed.password }
    }

    /// The camera as the form stands, with the typed port and without stray spaces: what Test plays,
    /// what the URL summary shows and what Save stores.
    private var editedCamera: Camera {
        var edited = camera
        edited.host = edited.host.trimmingCharacters(in: .whitespaces)
        edited.customMainUrl = edited.customMainUrl.trimmingCharacters(in: .whitespaces)
        edited.customSubUrl = edited.customSubUrl.trimmingCharacters(in: .whitespaces)
        if edited.brand != .custom, let port = PortField.number(portText) { edited.port = port }
        return edited
    }

    private func resolved(_ kind: StreamKind) -> String {
        editedCamera.streamUrl(kind).map(RtspUrl.redact) ?? "not set"
    }

    // MARK: - Validation

    private var hostError: String? {
        guard attemptedSave, nvr == nil, camera.brand != .custom, camera.customMainUrl.isBlank else { return nil }
        return HostFields.error(host: camera.host, isName: hostIsName)
    }

    private var portError: String? {
        guard attemptedSave, nvr == nil, camera.brand != .custom else { return nil }
        return PortField.error(portText)
    }

    private var urlError: String? {
        guard attemptedSave else { return nil }
        for url in [camera.customMainUrl, camera.customSubUrl] where !url.isBlank && !RtspUrl.isRtsp(url) {
            return "Enter an rtsp:// URL"
        }
        if camera.brand == .custom && camera.customMainUrl.isBlank && camera.customSubUrl.isBlank {
            return "Enter at least one stream URL"
        }
        return nil
    }

    private func save() {
        attemptedSave = true
        guard hostError == nil, portError == nil, urlError == nil else { return }
        var saved = editedCamera
        saved.name = saved.name.trimmingCharacters(in: .whitespacesAndNewlines)
        if saved.name.isEmpty { saved.name = automaticName ?? store.nextCameraName(groupId: saved.groupId) }
        if case .edit(let original) = mode, original.groupId != saved.groupId {
            // Moving renames a camera with an automatic name, as in the camera list.
            var unmoved = saved
            unmoved.groupId = original.groupId
            store.upsert(unmoved)
            store.move(saved.id, toGroup: saved.groupId)
        } else {
            store.upsert(saved)
        }
        dismiss()
    }
}
