@preconcurrency import MobileVLCKit
import os
import UIKit

/// The settings that affect how a stream is played, fixed for the life of a player.
struct PlaybackOptions: Equatable {
    var quality: QualityMode
    var forceTcp: Bool
    var withAudio: Bool
    var scaleMode: ScaleMode
}

/// Plays one camera stream into its own view, and keeps it playing: it reconnects after errors
/// with growing delays, notices when the picture stops, and explains failures in words a viewer
/// can act on.
///
/// The view can be moved between tiles while the stream keeps playing.
@MainActor
final class CameraPlayer: NSObject, ObservableObject {
    enum Status: Equatable {
        case connecting
        case playing
        case retrying(StreamFailure, at: Date)
        /// Not retried until the user asks (see `reconnectNow`).
        case stopped(StreamFailure)
    }

    @Published private(set) var status: Status = .connecting
    /// True once a picture has been drawn since the last (re)connect.
    @Published private(set) var hasPicture = false

    let camera: Camera
    let stream: StreamKind
    let options: PlaybackOptions
    /// The view VLC draws into; a tile shows it.
    let videoView: VideoSurfaceView

    private var player: VLCMediaPlayer?
    private var watchdog: Timer?
    private var reconnectTask: Task<Void, Never>?
    private var diagnoseTask: Task<Void, Never>?
    private var failures = 0
    private var hasEverPlayed = false
    private var released = false
    private var connectedAt = Date()
    private var lastProgressAt = Date()
    private var lastDisplayedPictures: Int32 = 0
    private var lastDemuxBytes: Int32 = 0
    private var mediaArrived = false

    private static let log = Logger(subsystem: "com.camviewtv.ios", category: "CameraPlayer")
    private static let stallTimeout: TimeInterval = 15
    private static let retryDelays: [TimeInterval] = [2, 4, 8, 15, 30]

    /// VLC options for each player's own VLC instance. VLC remembers the credentials that worked
    /// for a camera and silently retries with them when the URL's are refused, per instance and,
    /// with a keystore, across launches: a changed or wrong password would then go unnoticed. An
    /// instance per player and no keystore make every connection use exactly the saved login.
    private static let vlcOptions = ["--no-osd", "--keystore=none"]

    init(camera: Camera, stream: StreamKind, options: PlaybackOptions) {
        self.camera = camera
        self.stream = stream
        self.options = options
        videoView = VideoSurfaceView()
        super.init()
        videoView.onResize = { [weak self] size in self?.applyScale(for: size) }
    }

    func start() {
        guard !released else { return }
        connect()
    }

    /// Retries immediately, also after a `stopped` error.
    func reconnectNow() {
        guard !released else { return }
        failures = 0
        connect()
    }

    func release() {
        guard !released else { return }
        released = true
        reconnectTask?.cancel()
        diagnoseTask?.cancel()
        stopVLC()
    }

    // MARK: - Connecting

    private func connect() {
        reconnectTask?.cancel()
        diagnoseTask?.cancel()
        stopVLC()
        guard let urlString = camera.streamUrl(stream), let url = URL(string: urlString) else {
            status = .stopped(StreamFailure(kind: .notConfigured))
            return
        }
        let media = VLCMedia(url: url)
        media.addOptions([
            "network-caching": options.quality.bufferMs,
            "clock-jitter": 0,
            // Main streams of 4K cameras need far more than the 250 kB default per frame.
            "rtsp-frame-buffer-size": stream == .main ? 2_000_000 : 500_000,
        ])
        if options.forceTcp { media.addOption(":rtsp-tcp") }
        if !options.withAudio { media.addOption(":no-audio") }

        let vlc = VLCMediaPlayer(library: VLCLibrary(options: Self.vlcOptions))
        vlc.delegate = self
        vlc.drawable = videoView
        vlc.media = media
        player = vlc

        status = .connecting
        hasPicture = false
        mediaArrived = false
        lastDisplayedPictures = 0
        lastDemuxBytes = 0
        connectedAt = Date()
        lastProgressAt = connectedAt
        applyScale(for: videoView.bounds.size)
        vlc.play()

        watchdog = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.checkProgress() }
        }
    }

    /// Stops VLC without blocking the interface (VLCKit stops asynchronously), and keeps the stopped
    /// player alive until it has closed its stream; see `VLCRetirement`.
    private func stopVLC() {
        watchdog?.invalidate()
        watchdog = nil
        guard let vlc = player else { return }
        player = nil
        vlc.delegate = nil
        VLCRetirement.retire(vlc)
    }

    // MARK: - Watching the picture

    /// Called every second: notices the first picture, and pictures that stop coming.
    private func checkProgress() {
        // No local reference to the VLC player is kept: see VLCRetirement.
        guard let stats = player?.media?.statistics else { return }
        if stats.demuxReadBytes > lastDemuxBytes {
            lastDemuxBytes = stats.demuxReadBytes
            mediaArrived = true
        }
        if stats.displayedPictures > lastDisplayedPictures {
            lastDisplayedPictures = stats.displayedPictures
            lastProgressAt = Date()
            if !hasPicture {
                hasPicture = true
                hasEverPlayed = true
                failures = 0
            }
            if status != .playing { status = .playing }
            return
        }
        if Date().timeIntervalSince(lastProgressAt) > Self.stallTimeout {
            let kind = StreamFailure.noPicture(
                wasPlaying: hasPicture,
                hasEverPlayed: hasEverPlayed,
                isNvrChannel: camera.usesChannel,
                mediaArrived: mediaArrived
            )
            Self.log.info("\(self.camera.name, privacy: .private): no picture for \(Int(Self.stallTimeout)) s (\(String(describing: kind), privacy: .public))")
            scheduleRetry(StreamFailure(kind: kind))
        }
    }

    private func handleVLCFailure(ended: Bool) {
        guard !released, player != nil else { return }
        stopVLC()
        if ended && hasPicture {
            scheduleRetry(StreamFailure(kind: .ended))
            return
        }
        // Ask the camera why: a wrong password must not be retried.
        guard let url = camera.streamUrl(stream) else { return }
        diagnoseTask = Task { [weak self] in
            let failure = await RtspProbe.diagnose(url) ?? StreamFailure(kind: ended ? .ended : .noVideo)
            guard let self, !Task.isCancelled, !self.released else { return }
            Self.log.info("\(self.camera.name, privacy: .private): stream failed (\(String(describing: failure.kind), privacy: .public))")
            if failure.stopsRetrying {
                self.status = .stopped(failure)
            } else {
                self.scheduleRetry(failure)
            }
        }
    }

    private func scheduleRetry(_ failure: StreamFailure) {
        guard !released else { return }
        stopVLC()
        hasPicture = false
        // A wrong path or an empty NVR channel will not fix itself quickly; do not hammer the camera.
        let delay = failure.retriesSlowly ? Self.retryDelays.last! : Self.retryDelays[min(failures, Self.retryDelays.count - 1)]
        failures += 1
        status = .retrying(failure, at: Date().addingTimeInterval(delay))
        reconnectTask?.cancel()
        reconnectTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
            guard let self, !Task.isCancelled, !self.released else { return }
            self.connect()
        }
    }

    // MARK: - Scaling

    private func applyScale(for size: CGSize) {
        guard let vlc = player else { return }
        switch options.scaleMode {
        case .fit:
            vlc.videoAspectRatio = nil
        case .stretch:
            guard size.width >= 1, size.height >= 1 else { return }
            // VLC copies the string.
            let ratio = strdup("\(Int(size.width)):\(Int(size.height))")
            vlc.videoAspectRatio = ratio
            free(ratio)
        }
    }
}

extension CameraPlayer: VLCMediaPlayerDelegate {
    nonisolated func mediaPlayerStateChanged(_ aNotification: Notification) {
        guard let vlc = aNotification.object as? VLCMediaPlayer else { return }
        let state = vlc.state
        // Compared by identity: holding the VLC player in this block could make the main thread
        // release it last (see VLCRetirement).
        let id = ObjectIdentifier(vlc)
        DispatchQueue.main.async { [weak self] in
            guard let self, let current = self.player, ObjectIdentifier(current) == id else { return }
            switch state {
            case .error: self.handleVLCFailure(ended: false)
            case .ended: self.handleVLCFailure(ended: true)
            default: break
            }
        }
    }
}

/// Holds stopped VLC players until they have closed their stream, then releases them off the
/// main thread.
///
/// Releasing a VLC player destroys it at once, waiting for its stream thread to end; that thread
/// removes its video view on the main thread. A player released on the main thread while it is
/// still stopping (VLCKit's `stop` is asynchronous) therefore deadlocks the app. Players are kept
/// here until VLC reports them stopped, so destroying them no longer waits for anything.
@MainActor
enum VLCRetirement {
    private static var retiring: [VLCMediaPlayer] = []
    private static var timer: Timer?
    private static let log = Logger(subsystem: "com.camviewtv.ios", category: "VLCRetirement")

    /// Players still closing their stream (for tests).
    static var count: Int { retiring.count }

    static func retire(_ player: VLCMediaPlayer) {
        player.stop()
        retiring.append(player)
        guard timer == nil else { return }
        timer = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { _ in
            MainActor.assumeIsolated { releaseStopped() }
        }
    }

    private static func releaseStopped() {
        let stopped = retiring.filter { $0.state == .stopped }
        guard !stopped.isEmpty else { return }
        retiring.removeAll { $0.state == .stopped }
        if retiring.isEmpty {
            timer?.invalidate()
            timer = nil
        }
        if retiring.count > 32 {
            log.error("\(retiring.count, privacy: .public) VLC players are still stopping")
        }
        DispatchQueue.global(qos: .utility).async { withExtendedLifetime(stopped) {} }
    }
}

/// The view a camera's video is drawn in. It reports size changes, so a stretched picture can
/// follow its tile.
final class VideoSurfaceView: UIView {
    var onResize: ((CGSize) -> Void)?
    private var lastSize: CGSize = .zero

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        clipsToBounds = true
        isUserInteractionEnabled = false
    }

    required init?(coder: NSCoder) { fatalError("not used from storyboards") }

    override func layoutSubviews() {
        super.layoutSubviews()
        if bounds.size != lastSize {
            lastSize = bounds.size
            onResize?(bounds.size)
        }
    }
}
