import Combine
import Foundation

/// What the live view shows and the players behind it.
///
/// Players are kept by camera, stream and playback options: a camera that stays on screen (after
/// a page change, a layout change or a tile move) keeps playing without reconnecting, and every
/// player no longer shown is released at once, so the camera or NVR is not left with idle sessions.
@MainActor
final class LiveViewModel: ObservableObject {
    struct Tile: Identifiable, Equatable {
        /// Position on the page, from 0; the number shown on the tile is `index + 1`.
        let slot: Int
        /// Position in the whole live-view list.
        let index: Int
        let camera: Camera
        let player: CameraPlayer?

        var id: String { camera.id }

        static func == (a: Tile, b: Tile) -> Bool {
            a.slot == b.slot && a.index == b.index && a.camera == b.camera && a.player === b.player
        }
    }

    @Published private(set) var tiles: [Tile] = []
    @Published private(set) var cameras: [Camera] = []
    /// Index of the camera shown alone, in `cameras`, or nil for the grid.
    @Published private(set) var fullScreenIndex: Int?
    /// The camera being moved to another position, if any.
    @Published private(set) var movingCameraId: String?
    @Published var hint: String?

    let store: CameraStore
    let settings: AppSettings

    private var players: [String: CameraPlayer] = [:]
    private var isActive = false
    private var subscriptions: Set<AnyCancellable> = []
    private var tourTimer: Timer?
    private var hintTask: Task<Void, Never>?

    /// Delay between starting the players of a page, so an NVR is not hit by a burst of sessions.
    private static let connectStagger: TimeInterval = 0.15

    init(store: CameraStore, settings: AppSettings) {
        self.store = store
        self.settings = settings
        // objectWillChange fires before the change; RunLoop.main delivers after it.
        store.objectWillChange.receive(on: RunLoop.main).sink { [weak self] in self?.render() }.store(in: &subscriptions)
        settings.objectWillChange.receive(on: RunLoop.main).sink { [weak self] in
            self?.render()
            self?.scheduleTour()
        }.store(in: &subscriptions)
        render()
    }

    var layout: ScreenLayout { fullScreenIndex == nil ? settings.layout : LayoutCatalog.single }

    var pageCount: Int { Paging.pageCount(cameraCount: cameras.count, tilesPerPage: settings.layout.size) }

    var page: Int { Paging.clampPage(settings.page, cameraCount: cameras.count, tilesPerPage: settings.layout.size) }

    var hasHiddenCameras: Bool { cameras.count < store.cameras.count }

    var movingCamera: Camera? { movingCameraId.flatMap(store.camera) }

    /// Plays while the live view is on screen, the app is in front and unlocked.
    func setActive(_ active: Bool) {
        guard active != isActive else { return }
        isActive = active
        render()
        scheduleTour()
    }

    // MARK: - Navigation

    func changePage(by delta: Int) {
        guard fullScreenIndex == nil else {
            stepFullScreen(by: delta)
            return
        }
        let count = pageCount
        guard count > 1 else { return }
        settings.page = (page + delta + count) % count
        scheduleTour()
    }

    func enterFullScreen(_ tile: Tile) {
        guard movingCameraId == nil else { return }
        fullScreenIndex = tile.index
        render()
        scheduleTour()
    }

    func exitFullScreen() {
        guard let index = fullScreenIndex else { return }
        fullScreenIndex = nil
        // Back on the page that holds the camera that was full screen.
        settings.page = index / settings.layout.size
        render()
        scheduleTour()
    }

    private func stepFullScreen(by delta: Int) {
        guard let index = fullScreenIndex, cameras.count > 1 else { return }
        fullScreenIndex = (index + delta + cameras.count) % cameras.count
        render()
    }

    func setLayout(_ layout: ScreenLayout) {
        // Keep the first camera of the current page on screen.
        let first = Paging.firstIndex(page: page, tilesPerPage: settings.layout.size)
        settings.layoutId = layout.id
        settings.page = first / layout.size
    }

    // MARK: - Tile actions

    func reconnect(_ tile: Tile) { tile.player?.reconnectNow() }

    func removeFromLiveView(_ tile: Tile) {
        store.setHiddenFromLive(tile.camera.id, true)
        showHint("\(tile.camera.name) removed from the live view. Bring it back with View › Hidden cameras.")
    }

    func startMoving(_ tile: Tile) {
        fullScreenIndex = nil
        movingCameraId = tile.camera.id
        hint = nil
        render()
        scheduleTour()
    }

    func cancelMoving() {
        movingCameraId = nil
        scheduleTour()
    }

    /// Drops the camera being moved onto `tile`: the two change places.
    func drop(on tile: Tile) {
        guard let moving = movingCamera else { return }
        if moving.id == tile.camera.id {
            cancelMoving()
            return
        }
        if store.swap(moving.id, tile.camera.id) {
            cancelMoving()
        } else {
            showHint("\(moving.name) can only change places with cameras of its group. To change its group, use Cameras › Move to another group.")
        }
    }

    func showHint(_ text: String) {
        hint = text
        hintTask?.cancel()
        hintTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            guard !Task.isCancelled else { return }
            self?.hint = nil
        }
    }

    // MARK: - Players

    /// Works out the tiles of the current page and starts or releases players to match.
    func render() {
        cameras = store.liveViewCameras
        if let index = fullScreenIndex, !cameras.indices.contains(index) { fullScreenIndex = nil }
        if let moving = movingCameraId, !cameras.contains(where: { $0.id == moving }) { movingCameraId = nil }

        let shown: [(index: Int, camera: Camera)]
        if let index = fullScreenIndex {
            shown = [(index, cameras[index])]
        } else {
            let first = Paging.firstIndex(page: page, tilesPerPage: settings.layout.size)
            shown = Array(cameras.enumerated().dropFirst(first).prefix(settings.layout.size)).map { ($0.offset, $0.element) }
        }

        var kept: [String: CameraPlayer] = [:]
        var newTiles: [Tile] = []
        var started = 0
        for (slot, entry) in shown.enumerated() {
            var player: CameraPlayer?
            if isActive, let stream = entry.camera.resolveStream(settings.quality.preferredStream(tilesOnScreen: shown.count)) {
                let options = PlaybackOptions(
                    quality: settings.quality,
                    forceTcp: settings.forceTcp,
                    withAudio: fullScreenIndex != nil && settings.audioInFullScreen,
                    scaleMode: settings.scaleMode
                )
                let key = Self.playerKey(entry.camera, stream, options)
                if let existing = kept[key] ?? players[key] {
                    player = existing
                } else {
                    let created = CameraPlayer(camera: entry.camera, stream: stream, options: options)
                    let delay = Double(started) * Self.connectStagger
                    started += 1
                    Task { @MainActor [weak created] in
                        if delay > 0 { try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000)) }
                        created?.start()
                    }
                    player = created
                }
                kept[key] = player
            }
            newTiles.append(Tile(slot: slot, index: entry.index, camera: entry.camera, player: player))
        }
        for (key, player) in players where kept[key] !== player {
            player.release()
        }
        players = kept
        if newTiles != tiles { tiles = newTiles }
    }

    /// A camera whose settings changed (address, password...) gets a new player.
    private static func playerKey(_ camera: Camera, _ stream: StreamKind, _ options: PlaybackOptions) -> String {
        let url = camera.streamUrl(stream) ?? ""
        return "\(camera.id)|\(stream.rawValue)|\(url.hashValue)|\(options.quality.rawValue)|\(options.forceTcp)|\(options.withAudio)|\(options.scaleMode.rawValue)"
    }

    // MARK: - Page tour

    private func scheduleTour() {
        tourTimer?.invalidate()
        tourTimer = nil
        let seconds = settings.pageTourSeconds
        guard isActive, seconds > 0, fullScreenIndex == nil, movingCameraId == nil, pageCount > 1 else { return }
        tourTimer = Timer.scheduledTimer(withTimeInterval: TimeInterval(seconds), repeats: true) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                let count = self.pageCount
                if count > 1 { self.settings.page = (self.page + 1) % count }
            }
        }
    }
}
