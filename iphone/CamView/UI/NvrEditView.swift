import SwiftUI

/// Adds or edits an NVR: its address and login, entered once for all of its cameras, and which of its
/// channels are on. The preview steps through the channels to see which have a camera.
struct NvrEditView: View {
    enum Mode: Identifiable {
        /// A new NVR, whose cameras go to the group `groupId` by default.
        case add(groupId: String?)
        case edit(Nvr)

        var id: String {
            switch self {
            case .add(let groupId): "add-\(groupId ?? "")"
            case .edit(let nvr): "edit-\(nvr.id)"
            }
        }
    }

    /// Shown over the form: why it cannot be saved, or a question to answer before it is saved or the
    /// NVR deleted.
    private enum Question {
        case invalid(String)
        case removeCameras([Camera])
        case combine
        case delete
    }

    @ObservedObject var store: CameraStore
    /// The saved NVR, or nil for a new one.
    private let existing: Nvr?

    @EnvironmentObject private var settings: AppSettings
    @Environment(\.dismiss) private var dismiss

    @State private var nvr: Nvr
    @State private var portText: String
    @State private var hostIsName: Bool
    @State private var newChannelsGroup: ChannelGroup
    /// Channels switched in this form; the others are as saved, or on when they are new.
    @State private var switched: [Int: Bool] = [:]
    @State private var attemptedSave = false
    @State private var preview: CameraPlayer?
    @State private var previewChannel: Int?
    @State private var question: Question?

    init(store: CameraStore, mode: Mode) {
        self.store = store
        let initial: Nvr
        let group: ChannelGroup
        switch mode {
        case .add(let groupId):
            existing = nil
            initial = Nvr(name: CameraData.nextNvrName(brand: .reolink, nvrs: store.nvrs), brand: .reolink, host: "", username: "admin")
            group = store.group(groupId).map { .existing($0.id) } ?? .namedAfterNvr
        case .edit(let nvr):
            existing = nvr
            initial = nvr
            // Added channels join the NVR's other cameras by default.
            let cameras = store.data.cameras(ofNvr: nvr.id)
            group = cameras.isEmpty ? .namedAfterNvr : store.group(cameras.last?.groupId).map { .existing($0.id) } ?? .none
        }
        _nvr = State(initialValue: initial)
        _portText = State(initialValue: String(initial.port))
        _hostIsName = State(initialValue: HostAddress.needsLetters(initial.host))
        _newChannelsGroup = State(initialValue: group)
    }

    var body: some View {
        NavigationStack {
            Form {
                previewSection
                Section {
                    TextField("Name", text: $nvr.name)
                        .textInputAutocapitalization(.words)
                    Picker("Brand", selection: brandBinding) {
                        ForEach(Brand.allCases.filter { $0 != .custom }) { Text($0.label).tag($0) }
                    }
                } footer: {
                    if let brandHelp { Text(brandHelp) }
                }
                Section {
                    HostFields(host: $nvr.host, isName: $hostIsName)
                    PortField(text: $portText)
                } header: {
                    Text("IP address or host name")
                } footer: {
                    if attemptedSave, let error = connectionError { Text(error).foregroundStyle(.red) }
                }
                LoginSection(username: $nvr.username, password: $nvr.password)
                rangeSection
                channelsSection
                if existing != nil {
                    Section {
                        Button("Delete NVR", role: .destructive) { question = .delete }
                    }
                }
            }
            .navigationTitle(existing == nil ? "Add NVR" : "Edit NVR")
            .navigationBarTitleDisplayMode(.inline)
            .scrollDismissesKeyboard(.interactively)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Save", action: save).fontWeight(.semibold) }
                KeyboardDoneButton()
            }
            .alert(questionTitle, isPresented: Binding(get: { question != nil }, set: { if !$0 { question = nil } }), presenting: question) { question in
                switch question {
                case .invalid:
                    EmptyView()
                case .removeCameras:
                    Button("Delete", role: .destructive) { askToCombineOrFinish() }
                case .combine:
                    Button("Combine") { finish(combine: true) }
                    Button("Keep separate") { finish(combine: false) }
                case .delete:
                    Button("Delete", role: .destructive, action: delete)
                }
                if case .invalid = question {
                    Button("OK", role: .cancel) {}
                } else {
                    Button("Cancel", role: .cancel) {}
                }
            } message: { question in
                Text(message(for: question))
            }
            .onDisappear { preview?.release() }
        }
    }

    // MARK: - Fields

    /// An automatic name follows the brand; a typed one stays.
    private var brandBinding: Binding<Brand> {
        Binding(
            get: { nvr.brand },
            set: { brand in
                if nvr.name == CameraData.nextNvrName(brand: nvr.brand, nvrs: store.nvrs) {
                    nvr.name = CameraData.nextNvrName(brand: brand, nvrs: store.nvrs)
                }
                nvr.brand = brand
            }
        )
    }

    private var brandHelp: String? {
        switch nvr.brand {
        case .reolink: "Enable RTSP on the NVR first (Network › Advanced › Port settings)."
        case .dahua: "RTSP is on by default."
        case .hikvision, .custom: nil
        }
    }

    private var connectionError: String? {
        HostFields.error(host: nvr.host, isName: hostIsName) ?? PortField.error(portText)
    }

    /// The NVR as the form stands: what Test plays and what Save stores.
    private var editedNvr: Nvr {
        var edited = nvr
        edited.host = edited.host.trimmingCharacters(in: .whitespaces)
        edited.port = PortField.number(portText) ?? edited.port
        edited.name = edited.name.trimmingCharacters(in: .whitespacesAndNewlines)
        if edited.name.isEmpty { edited.name = existing?.name ?? CameraData.nextNvrName(brand: edited.brand, nvrs: store.nvrs) }
        return edited
    }

    // MARK: - Channels

    private var rangeSection: some View {
        Section {
            Stepper(value: $nvr.firstChannel, in: Camera.minChannel...nvr.lastChannel) {
                LabeledContent("First channel", value: String(nvr.firstChannel))
            }
            Stepper(value: $nvr.lastChannel, in: nvr.firstChannel...Camera.maxChannel) {
                LabeledContent("Last channel", value: String(nvr.lastChannel))
            }
            Picker("New channels", selection: $newChannelsGroup) {
                ForEach(store.groups) { Text($0.name).tag(ChannelGroup.existing($0.id)) }
                Text("New group: \(editedNvr.name)").tag(ChannelGroup.namedAfterNvr)
                Text("Not in a group").tag(ChannelGroup.none)
            }
        } footer: {
            Text("The group that new channels are added to.")
        }
    }

    private var channelsSection: some View {
        let cameras = store.data.cameras(ofNvr: nvr.id)
        return Section {
            HStack {
                Button("All on") { switchAll(true) }
                Spacer()
                Button("All off") { switchAll(false) }
            }
            .buttonStyle(.borderless)
            ForEach(nvr.channels, id: \.self) { channel in
                let names = cameras.filter { $0.channel == channel }.map(\.name).joined(separator: ", ")
                Toggle(isOn: Binding(get: { isOn(channel, cameras) }, set: { switched[channel] = $0 })) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Channel \(channel)")
                        if !names.isEmpty { Text(names).font(.caption).foregroundStyle(.secondary) }
                    }
                }
            }
        } header: {
            Text("Channels")
        } footer: {
            Text("Switch on the channels to watch. A channel you switch off keeps its name, group and place.")
        }
    }

    private func isOn(_ channel: Int, _ cameras: [Camera]) -> Bool {
        if let isOn = switched[channel] { return isOn }
        let onChannel = cameras.filter { $0.channel == channel }
        if !onChannel.isEmpty { return onChannel.contains { !$0.hiddenFromLive } }
        // A channel of the saved range without a camera was left off; one new to the range starts on.
        return existing?.channels.contains(channel) != true
    }

    private var shownChannels: Set<Int> {
        let cameras = store.data.cameras(ofNvr: nvr.id)
        return Set(nvr.channels.filter { isOn($0, cameras) })
    }

    private func switchAll(_ on: Bool) {
        for channel in nvr.channels { switched[channel] = on }
    }

    // MARK: - Preview

    private var previewSection: some View {
        Section {
            StreamPreview(player: preview, hint: "Choose Test to check the address and login.")
            HStack {
                Button("Test") { test(step: 0) }
                Spacer()
                if let previewChannel { Text("Channel \(previewChannel)").font(.footnote).foregroundStyle(.secondary) }
                Spacer()
                Button("Next channel") { test(step: 1) }
            }
            .buttonStyle(.borderless)
        }
    }

    /// Plays the channel in the preview again, or the one `step` further, going round the range.
    private func test(step: Int) {
        attemptedSave = true
        guard connectionError == nil else { return }
        let channel: Int
        if let current = previewChannel, nvr.channels.contains(current) {
            channel = current + step > nvr.lastChannel ? nvr.firstChannel : current + step
        } else {
            channel = shownChannels.min() ?? nvr.firstChannel
        }
        preview?.release()
        let player = CameraPlayer(
            camera: editedNvr.camera(channel: channel),
            stream: .sub,
            options: PlaybackOptions(quality: settings.quality, forceTcp: settings.forceTcp, withAudio: false, scaleMode: .fit)
        )
        preview = player
        previewChannel = channel
        player.start()
    }

    // MARK: - Save and delete

    private func save() {
        attemptedSave = true
        // The form is long: an error next to its field can be off the screen.
        if let connectionError {
            question = .invalid(connectionError)
            return
        }
        // A new NVR with every channel off would have no cameras.
        if existing == nil && shownChannels.isEmpty {
            question = .invalid("Switch at least one channel on.")
            return
        }
        let removed = store.data.camerasOutsideRange(of: editedNvr)
        if removed.isEmpty { askToCombineOrFinish() } else { question = .removeCameras(removed) }
    }

    /// When the address is new and other entries use it too, asks whether to make them part of this NVR.
    private func askToCombineOrFinish() {
        let edited = editedNvr
        let addressChanged = existing?.isSameDevice(brand: edited.brand, host: edited.host, port: edited.port) != true
        if addressChanged && store.data.hasOthers(onDeviceOf: edited) {
            // After the current question, if any, has closed.
            Task { question = .combine }
        } else {
            finish(combine: false)
        }
    }

    private func finish(combine: Bool) {
        store.saveNvr(editedNvr, shownChannels: shownChannels, newChannelsGroup: newChannelsGroup, combine: combine)
        dismiss()
    }

    private func delete() {
        store.deleteNvr(nvr.id)
        dismiss()
    }

    private var questionTitle: String {
        switch question {
        case .invalid: "Not saved yet"
        case .removeCameras(let cameras): cameras.count == 1 ? "Delete 1 camera?" : "Delete \(cameras.count) cameras?"
        case .combine: "Combine cameras?"
        case .delete: "Delete \(nvr.name)?"
        case nil: ""
        }
    }

    private func message(for question: Question) -> String {
        switch question {
        case .invalid(let reason):
            return reason
        case .removeCameras(let cameras):
            return "The new channel range leaves out \(cameras.map(\.name).joined(separator: ", "))."
        case .combine:
            return "Other cameras already use the address \(editedNvr.address). They keep their names and groups, and use the login entered here."
        case .delete:
            let count = store.data.cameras(ofNvr: nvr.id).count
            return count == 1 ? "Its camera is deleted too." : "Its \(count) cameras are deleted too."
        }
    }
}
