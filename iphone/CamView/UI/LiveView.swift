import SwiftUI

/// The camera wall: the current page of the layout, with the controls around it.
struct LiveView: View {
    @ObservedObject var model: LiveViewModel
    @ObservedObject var store: CameraStore
    @ObservedObject var settings: AppSettings
    /// False while the app is in the background or locked: no stream plays then. Streams keep
    /// playing while the app is only inactive (Control Center, a call banner), behind its cover.
    let isForeground: Bool

    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @State private var sheet: Sheet?
    @State private var chromeVisible = true
    @State private var chromeTimer: Task<Void, Never>?

    private enum Sheet: Identifiable {
        case cameras
        case settings
        case edit(Camera)
        case addNvr

        var id: String {
            switch self {
            case .cameras: "cameras"
            case .settings: "settings"
            case .edit(let camera): "edit-\(camera.id)"
            case .addNvr: "add-nvr"
            }
        }
    }

    /// Landscape on a phone: the video gets the whole screen and the controls float over it.
    private var isImmersive: Bool { verticalSizeClass == .compact }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if hasNothingToShow {
                VStack(spacing: 0) {
                    topBar
                    emptyContent.frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            } else if isImmersive {
                videoArea.ignoresSafeArea(edges: .horizontal)
                if chromeVisible {
                    VStack(spacing: 0) {
                        topBar.background(.ultraThinMaterial.opacity(0.9))
                        Spacer()
                        bottomBar.background(.ultraThinMaterial.opacity(0.9))
                    }
                    .transition(.opacity)
                }
            } else {
                VStack(spacing: 0) {
                    topBar
                    videoArea
                        .aspectRatio(16.0 / 9.0, contentMode: .fit)
                        .layoutPriority(1)
                    Spacer(minLength: 0)
                    bottomBar
                }
            }
            hintBanner
        }
        .preferredColorScheme(.dark)
        .statusBarHidden(isImmersive && !chromeVisible)
        .persistentSystemOverlays(isImmersive && !chromeVisible ? .hidden : .automatic)
        .sheet(item: $sheet, onDismiss: updateActive) { sheet in
            switch sheet {
            case .cameras: CamerasView(store: store)
            case .settings: SettingsView(settings: settings)
            case .edit(let camera): CameraEditView(store: store, mode: .edit(camera))
            case .addNvr: NvrEditView(store: store, mode: .add(groupId: nil))
            }
        }
        .onAppear(perform: updateActive)
        .onDisappear {
            // Removed while the app is locked.
            model.setActive(false)
            UIApplication.shared.isIdleTimerDisabled = false
        }
        .onChange(of: isForeground) { _ in updateActive() }
        .onChange(of: sheet?.id) { _ in updateActive() }
        .onChange(of: settings.keepScreenOn) { _ in updateActive() }
        .onChange(of: isImmersive) { _ in showChrome() }
        .alert("Could not save", isPresented: Binding(get: { store.saveError != nil }, set: { if !$0 { store.saveError = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(store.saveError ?? "")
        }
    }

    private func updateActive() {
        let active = isForeground && sheet == nil
        model.setActive(active)
        UIApplication.shared.isIdleTimerDisabled = active && settings.keepScreenOn
        showChrome()
    }

    // MARK: - Video

    private var videoArea: some View {
        GeometryReader { geometry in
            let area = fittedArea(in: geometry.size)
            ZStack(alignment: .topLeading) {
                ForEach(model.tiles) { tile in
                    let frame = model.layout.cells[tile.slot].frame(in: area.size)
                    tileView(tile, isCompact: frame.height < 130)
                        .frame(width: frame.width, height: frame.height)
                        .offset(x: area.minX + frame.minX, y: area.minY + frame.minY)
                }
            }
            .frame(width: geometry.size.width, height: geometry.size.height, alignment: .topLeading)
            .contentShape(Rectangle())
            .gesture(pageSwipe)
            .onTapGesture { toggleChrome() }
        }
    }

    /// The largest 16:9 rectangle that fits, centred: the shape of camera pictures and NVR walls.
    private func fittedArea(in size: CGSize) -> CGRect {
        let ratio: CGFloat = 16.0 / 9.0
        var width = size.width
        var height = width / ratio
        if height > size.height {
            height = size.height
            width = height * ratio
        }
        return CGRect(x: (size.width - width) / 2, y: (size.height - height) / 2, width: width, height: height)
    }

    private func tileView(_ tile: LiveViewModel.Tile, isCompact: Bool) -> some View {
        TileView(
            tile: tile,
            showNames: settings.showNames,
            isCompact: isCompact,
            isMoving: model.movingCameraId == tile.camera.id,
            isMoveTarget: model.movingCameraId != nil && model.movingCameraId != tile.camera.id
        )
        .contentShape(Rectangle())
        .onTapGesture(count: 2) {
            guard model.movingCameraId == nil else { return }
            if model.fullScreenIndex == nil { model.enterFullScreen(tile) } else { model.exitFullScreen() }
        }
        .onTapGesture {
            if model.movingCameraId != nil { model.drop(on: tile) } else { toggleChrome() }
        }
        .contextMenu { tileMenu(tile) }
    }

    @ViewBuilder
    private func tileMenu(_ tile: LiveViewModel.Tile) -> some View {
        if model.fullScreenIndex == nil {
            Button { model.enterFullScreen(tile) } label: { Label("Full screen", systemImage: "arrow.up.left.and.arrow.down.right") }
            if model.cameras.count > 1 {
                Button { model.startMoving(tile) } label: { Label("Move to another position", systemImage: "arrow.up.and.down.and.arrow.left.and.right") }
            }
        } else {
            Button { model.exitFullScreen() } label: { Label("Back to grid", systemImage: "square.grid.2x2") }
        }
        Button { model.reconnect(tile) } label: { Label("Reconnect", systemImage: "arrow.clockwise") }
        Button { sheet = .edit(tile.camera) } label: { Label("Edit camera", systemImage: "pencil") }
        Button(role: .destructive) { model.removeFromLiveView(tile) } label: { Label("Remove from live view", systemImage: "eye.slash") }
    }

    private var pageSwipe: some Gesture {
        DragGesture(minimumDistance: 40)
            .onEnded { value in
                let dx = value.translation.width
                guard abs(dx) > abs(value.translation.height) * 1.5 else { return }
                model.changePage(by: dx < 0 ? 1 : -1)
            }
    }

    /// No camera at all, or none left once hidden groups and cameras are taken out.
    private var hasNothingToShow: Bool { model.cameras.isEmpty }

    @ViewBuilder
    private var emptyContent: some View {
        if store.cameras.isEmpty {
            emptyState(title: "No cameras yet",
                       body: "Add your NVR to get all of its cameras at once, or add Reolink, Dahua, Hikvision and other RTSP cameras one by one.",
                       action: "Add NVR", perform: { sheet = .addNvr },
                       secondAction: "Add cameras one by one", performSecond: { sheet = .cameras })
        } else {
            emptyState(title: "Nothing to show here",
                       body: "The groups shown have no cameras, or their cameras were removed from the live view.",
                       action: "Show all cameras") { store.showAll() }
        }
    }

    private func emptyState(title: String, body: String, action: String, perform: @escaping () -> Void,
                            secondAction: String? = nil, performSecond: @escaping () -> Void = {}) -> some View {
        VStack(spacing: 12) {
            Image(systemName: "video.badge.plus").font(.largeTitle).foregroundStyle(.secondary)
            Text(title).font(.title3.weight(.semibold))
            Text(body).font(.callout).foregroundStyle(.secondary).multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true).frame(maxWidth: 420)
            Button(action, action: perform).buttonStyle(.borderedProminent)
            if let secondAction { Button(secondAction, action: performSecond) }
        }
        .padding(24)
    }

    // MARK: - Controls

    private var topBar: some View {
        HStack(spacing: 4) {
            Text("CamView").font(.headline)
            Spacer()
            layoutMenu
            qualityMenu
            viewMenu
            Button { sheet = .cameras } label: { Image(systemName: "video").frame(width: 40, height: 40) }
                .accessibilityLabel("Cameras")
            Button { sheet = .settings } label: { Image(systemName: "gearshape").frame(width: 40, height: 40) }
                .accessibilityLabel("Settings")
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 2)
        .foregroundStyle(.white)
    }

    private var layoutMenu: some View {
        Menu {
            Picker("Layout", selection: Binding(get: { settings.layoutId }, set: { id in model.setLayout(LayoutCatalog.byId(id)) })) {
                ForEach(LayoutCatalog.all) { layout in
                    Text(layout.label).tag(layout.id)
                }
            }
        } label: {
            Image(systemName: "rectangle.split.2x2").frame(width: 40, height: 40)
        }
        .accessibilityLabel("Layout: \(settings.layout.label)")
    }

    private var qualityMenu: some View {
        Menu {
            Picker("Picture quality", selection: $settings.quality) {
                ForEach(QualityMode.allCases) { mode in
                    Text(mode.label).tag(mode)
                }
            }
        } label: {
            Image(systemName: "dial.medium").frame(width: 40, height: 40)
        }
        .accessibilityLabel("Quality: \(settings.quality.label)")
    }

    private var viewMenu: some View {
        Menu {
            if store.groups.isEmpty {
                Text("You have no groups yet. Add them in Cameras.")
            } else {
                Section("Groups to show") {
                    ForEach(store.groups) { group in
                        Toggle(group.name, isOn: Binding(get: { !group.hiddenFromLive }, set: { store.setGroupHidden(group.id, !$0) }))
                    }
                }
            }
            let hidden = store.cameras.filter(\.hiddenFromLive)
            if !hidden.isEmpty {
                Menu("Hidden cameras (\(hidden.count))") {
                    ForEach(hidden) { camera in
                        Button(camera.name) { store.setHiddenFromLive(camera.id, false) }
                    }
                }
            }
            if model.hasHiddenCameras {
                Button("Show all cameras") { store.showAll() }
            }
        } label: {
            Image(systemName: "eye").frame(width: 40, height: 40)
        }
        .accessibilityLabel("Choose what to watch")
    }

    @ViewBuilder
    private var bottomBar: some View {
        HStack {
            if let moving = model.movingCamera {
                Text("Moving \(moving.name): tap where it should go").font(.footnote).lineLimit(2)
                Spacer()
                Button("Cancel") { model.cancelMoving() }
            } else if model.fullScreenIndex != nil {
                Button { model.exitFullScreen() } label: { Label("Back to grid", systemImage: "square.grid.2x2") }
                Spacer()
                pager(text: "\((model.fullScreenIndex ?? 0) + 1) / \(model.cameras.count)", enabled: model.cameras.count > 1)
            } else {
                Text(settings.layout.label).font(.footnote).foregroundStyle(.secondary)
                Spacer()
                pager(text: "Page \(model.page + 1) / \(model.pageCount)", enabled: model.pageCount > 1)
            }
        }
        .padding(.horizontal, 16)
        .frame(minHeight: 44)
        .foregroundStyle(.white)
    }

    private func pager(text: String, enabled: Bool) -> some View {
        HStack(spacing: 2) {
            Button { model.changePage(by: -1) } label: { Image(systemName: "chevron.left").frame(width: 40, height: 40) }
                .accessibilityLabel("Previous")
            Text(text).font(.footnote.monospacedDigit())
            Button { model.changePage(by: 1) } label: { Image(systemName: "chevron.right").frame(width: 40, height: 40) }
                .accessibilityLabel("Next")
        }
        .disabled(!enabled)
    }

    @ViewBuilder
    private var hintBanner: some View {
        if let hint = model.hint {
            VStack {
                Spacer()
                Text(hint)
                    .font(.footnote)
                    .multilineTextAlignment(.center)
                    .padding(12)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
                    .padding(.horizontal, 24)
                    .padding(.bottom, 56)
            }
            .transition(.opacity)
            .onTapGesture { model.hint = nil }
        }
    }

    // MARK: - Hiding the controls in landscape

    private func toggleChrome() {
        if chromeVisible && isImmersive {
            withAnimation { chromeVisible = false }
            chromeTimer?.cancel()
        } else {
            showChrome()
        }
    }

    private func showChrome() {
        withAnimation { chromeVisible = true }
        chromeTimer?.cancel()
        guard isImmersive else { return }
        chromeTimer = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            guard !Task.isCancelled, model.movingCameraId == nil else { return }
            withAnimation { chromeVisible = false }
        }
    }
}
