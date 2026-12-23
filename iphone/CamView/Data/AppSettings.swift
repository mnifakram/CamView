import Foundation

/// User preferences plus the live-view state that should survive closing the app.
@MainActor
final class AppSettings: ObservableObject {
    static let tourChoices = [0, 10, 20, 30, 60, 120]

    private let defaults: UserDefaults

    @Published var quality: QualityMode { didSet { defaults.set(quality.rawValue, forKey: Key.quality) } }
    /// RTP over the RTSP TCP connection: no packet loss artefacts on Wi-Fi. UDP has less overhead.
    @Published var forceTcp: Bool { didSet { defaults.set(forceTcp, forKey: Key.forceTcp) } }
    @Published var scaleMode: ScaleMode { didSet { defaults.set(scaleMode.rawValue, forKey: Key.scale) } }
    @Published var showNames: Bool { didSet { defaults.set(showNames, forKey: Key.showNames) } }
    @Published var audioInFullScreen: Bool { didSet { defaults.set(audioInFullScreen, forKey: Key.audio) } }
    /// Seconds between automatic page changes; 0 disables the tour.
    @Published var pageTourSeconds: Int { didSet { defaults.set(pageTourSeconds, forKey: Key.tour) } }
    /// Keeps the screen on while the live view is open, for a phone or iPad used as a monitor.
    @Published var keepScreenOn: Bool { didSet { defaults.set(keepScreenOn, forKey: Key.keepScreenOn) } }
    @Published var layoutId: String { didSet { defaults.set(layoutId, forKey: Key.layout) } }
    @Published var page: Int { didSet { defaults.set(page, forKey: Key.page) } }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        quality = QualityMode.fromId(defaults.string(forKey: Key.quality))
        forceTcp = defaults.object(forKey: Key.forceTcp) as? Bool ?? true
        scaleMode = ScaleMode.fromId(defaults.string(forKey: Key.scale))
        showNames = defaults.object(forKey: Key.showNames) as? Bool ?? true
        audioInFullScreen = defaults.bool(forKey: Key.audio)
        pageTourSeconds = defaults.integer(forKey: Key.tour)
        keepScreenOn = defaults.object(forKey: Key.keepScreenOn) as? Bool ?? true
        layoutId = defaults.string(forKey: Key.layout) ?? LayoutCatalog.defaultLayout.id
        page = defaults.integer(forKey: Key.page)
    }

    var layout: ScreenLayout { LayoutCatalog.byId(layoutId) }

    private enum Key {
        static let quality = "quality"
        static let forceTcp = "force_tcp"
        static let scale = "scale"
        static let showNames = "show_names"
        static let audio = "audio_full_screen"
        static let tour = "page_tour_seconds"
        static let keepScreenOn = "keep_screen_on"
        static let layout = "layout"
        static let page = "page"
    }
}
