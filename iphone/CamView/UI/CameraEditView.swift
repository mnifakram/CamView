import SwiftUI

/// Adds or edits one camera, with a preview of its streams before saving.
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
    @State private var showPassword = false
    @State private var attemptedSave = false
    @State private var preview: CameraPlayer?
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
                    Picker("Brand", selection: $camera.brand) {
                        ForEach(Brand.allCases) { Text($0.label).tag($0) }
                    }
                    if !store.groups.isEmpty {
                        Picker("Group", selection: groupBinding) {
                            Text("Not in a group").tag(String?.none)
                            ForEach(store.groups) { Text($0.name).tag(Optional($0.id)) }
                        }
                    }
                } footer: {
                    Text(camera.brand.help)
                }
                if camera.brand != .custom {
                    Section {
                        TextField(hostIsName ? "camera.example.com" : "192.168.1.64", text: $camera.host)
                            .keyboardType(hostIsName ? .URL : .decimalPad)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .textContentType(.URL)
                        Toggle("The address is a host name (for example DDNS)", isOn: $hostIsName)
                            .font(.footnote)
                        LabeledContent("RTSP port") {
                            TextField("554", text: $portText)
                                .keyboardType(.numberPad)
                                .multilineTextAlignment(.trailing)
                        }
                        Stepper(value: $camera.channel, in: Camera.minChannel...Camera.maxChannel) {
                            LabeledContent("Channel", value: String(camera.channel))
                        }
                    } header: {
                        Text("IP address or host name")
                    } footer: {
                        if let error = hostError { Text(error).foregroundStyle(.red) }
                        else if let error = portError { Text(error).foregroundStyle(.red) }
                    }
                }
                Section("Login") {
                    TextField("Username", text: $camera.username)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .textContentType(.username)
                    HStack {
                        Group {
                            if showPassword {
                                TextField("Password", text: $camera.password)
                            } else {
                                SecureField("Password", text: $camera.password)
                            }
                        }
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .textContentType(.password)
                        Button { showPassword.toggle() } label: {
                            Image(systemName: showPassword ? "eye.slash" : "eye").foregroundStyle(.secondary)
                        }
                        .buttonStyle(.borderless)
                        .accessibilityLabel(showPassword ? "Hide password" : "Show password")
                    }
                }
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
            .navigationTitle(isNew ? (store.group(camera.groupId).map { "Add camera to \($0.name)" } ?? "Add camera") : "Edit camera")
            .navigationBarTitleDisplayMode(.inline)
            .scrollDismissesKeyboard(.interactively)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Save", action: save).fontWeight(.semibold) }
                // The number pads of the address, port and channel fields have no Return key.
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button("Done") {
                        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
                    }
                }
            }
            .onChange(of: camera.customMainUrl) { moveCredentialsOut(of: \.customMainUrl, $0) }
            .onChange(of: camera.customSubUrl) { moveCredentialsOut(of: \.customSubUrl, $0) }
            .onChange(of: camera.host) { host in
                if HostAddress.needsLetters(host) { hostIsName = true }
            }
            .onDisappear { preview?.release() }
        }
    }

    // MARK: - Preview

    private var previewSection: some View {
        Section {
            ZStack {
                Color.black
                if let preview {
                    PreviewTile(player: preview)
                } else {
                    Text("Choose a test button to preview the stream here.")
                        .font(.footnote)
                        .foregroundStyle(.white.opacity(0.7))
                        .multilineTextAlignment(.center)
                        .padding()
                }
            }
            .aspectRatio(16.0 / 9.0, contentMode: .fit)
            .listRowInsets(EdgeInsets())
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
        if edited.brand != .custom, let port = Int(portText), (1...65535).contains(port) { edited.port = port }
        return edited
    }

    private func resolved(_ kind: StreamKind) -> String {
        editedCamera.streamUrl(kind).map(RtspUrl.redact) ?? "not set"
    }

    // MARK: - Validation

    private var hostError: String? {
        guard attemptedSave, camera.brand != .custom, camera.customMainUrl.isBlank else { return nil }
        let host = camera.host.trimmingCharacters(in: .whitespaces)
        if host.isEmpty { return "Enter the camera or NVR address" }
        if !hostIsName && !HostAddress.isIpv4(host) { return "Enter an IP address such as 192.168.1.64, or turn on the host name switch" }
        return nil
    }

    private var portError: String? {
        guard attemptedSave, camera.brand != .custom else { return nil }
        guard let port = Int(portText), (1...65535).contains(port) else { return "Enter a port between 1 and 65535" }
        return nil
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

/// The preview player of the camera form.
private struct PreviewTile: View {
    @ObservedObject var player: CameraPlayer

    var body: some View {
        ZStack {
            VideoSurface(player: player)
            if !player.hasPicture || isFailure {
                Text(statusText)
                    .font(.footnote)
                    .foregroundStyle(.white.opacity(0.8))
                    .multilineTextAlignment(.center)
                    .padding()
            }
        }
    }

    private var isFailure: Bool {
        switch player.status {
        case .retrying, .stopped: true
        default: false
        }
    }

    private var statusText: String {
        switch player.status {
        case .connecting, .playing: "Connecting…"
        case .retrying(let failure, _): "\(failure.message)\nRetrying…"
        case .stopped(let failure): failure.message
        }
    }
}
