@testable import CamView
import UIKit
import XCTest

/// Plays real RTSP streams through VLC. Runs only when a test camera is given, for example the
/// fake cameras of `tools/fake-cameras`:
///
///     TEST_RUNNER_CAMVIEW_TEST_RTSP='rtsp://admin:PASSWORD@127.0.0.1:8554/Preview_01_sub' xcodebuild test ...
///
/// The URL must play, and must need its password.
@MainActor
final class PlayerIntegrationTests: XCTestCase {
    private var window: UIWindow?

    private func testUrl() throws -> RtspUrl.Parsed {
        guard let url = ProcessInfo.processInfo.environment["CAMVIEW_TEST_RTSP"], !url.isEmpty else {
            throw XCTSkip("Set CAMVIEW_TEST_RTSP to a playable RTSP URL with credentials")
        }
        return RtspUrl.parse(url)
    }

    private func camera(_ parsed: RtspUrl.Parsed, password: String? = nil) -> Camera {
        Camera(name: "Test", brand: .custom, username: parsed.username, password: password ?? parsed.password, customMainUrl: parsed.url)
    }

    /// Shows the player's view on screen, as a tile would.
    private func show(_ player: CameraPlayer) {
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 640, height: 360))
        let controller = UIViewController()
        controller.view.backgroundColor = .black
        player.videoView.frame = controller.view.bounds
        controller.view.addSubview(player.videoView)
        window.rootViewController = controller
        window.isHidden = false
        self.window = window
    }

    /// Puts the tiles' video views on screen in a grid, as the live view does.
    private func show(_ tiles: [LiveViewModel.Tile]) {
        let window = self.window ?? UIWindow(frame: CGRect(x: 0, y: 0, width: 800, height: 450))
        let controller = UIViewController()
        controller.view.backgroundColor = .black
        for (i, tile) in tiles.enumerated() {
            guard let view = tile.player?.videoView else { continue }
            view.removeFromSuperview()
            view.frame = CGRect(x: CGFloat(i % 4) * 200, y: CGFloat(i / 4) * 225, width: 200, height: 112)
            controller.view.addSubview(view)
        }
        window.rootViewController = controller
        window.isHidden = false
        self.window = window
    }

    private func wait(for condition: @escaping () -> Bool, timeout: TimeInterval) async -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            try? await Task.sleep(nanoseconds: 200_000_000)
        }
        return condition()
    }

    func testStreamShowsPictures() async throws {
        let parsed = try testUrl()
        let player = CameraPlayer(camera: camera(parsed), stream: .main, options: PlaybackOptions(quality: .fluent, forceTcp: true, withAudio: false, scaleMode: .fit))
        show(player)
        player.start()
        defer { player.release() }
        let playing = await wait(for: { player.hasPicture }, timeout: 20)
        XCTAssertTrue(playing, "no picture; status \(player.status)")
        XCTAssertEqual(player.status, .playing)
    }

    func testWrongPasswordStopsWithoutRetrying() async throws {
        let parsed = try testUrl()
        let player = CameraPlayer(camera: camera(parsed, password: "definitely-wrong"), stream: .main, options: PlaybackOptions(quality: .fluent, forceTcp: true, withAudio: false, scaleMode: .fit))
        show(player)
        player.start()
        defer { player.release() }
        let stopped = await wait(for: { player.status == .stopped(StreamFailure(kind: .auth, rtspStatus: 401)) }, timeout: 25)
        XCTAssertTrue(stopped, "status \(player.status)")
    }

    func testProbeAcceptsTheRightPasswordAndRejectsAWrongOne() async throws {
        let parsed = try testUrl()
        let good = await RtspProbe.diagnose(RtspUrl.withCredentials(parsed.url, username: parsed.username, password: parsed.password))
        XCTAssertNil(good)
        let bad = await RtspProbe.diagnose(RtspUrl.withCredentials(parsed.url, username: parsed.username, password: "nope"))
        XCTAssertEqual(bad?.kind, .auth)
    }

    func testUnreachableCameraIsRetried() async throws {
        _ = try testUrl()
        let camera = Camera(name: "Nowhere", brand: .custom, customMainUrl: "rtsp://127.0.0.1:9/x")
        let player = CameraPlayer(camera: camera, stream: .main, options: PlaybackOptions(quality: .fluent, forceTcp: true, withAudio: false, scaleMode: .fit))
        show(player)
        player.start()
        defer { player.release() }
        let retrying = await wait(for: {
            if case .retrying(let failure, _) = player.status { return failure.kind == .unreachable }
            return false
        }, timeout: 25)
        XCTAssertTrue(retrying, "status \(player.status)")
    }

    /// Eight cameras of the fake NVR on one 2x4 page, then paging and a layout change: every tile
    /// gets a picture, each tile plays its own camera, players are reused or released as needed.
    func testLiveWallKeepsTilesAndPlayersInStep() async throws {
        let parsed = try testUrl()
        guard let components = URLComponents(string: parsed.url), let host = components.host else { return XCTFail("bad URL") }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = CameraStore(fileURL: directory.appendingPathComponent("cameras.json"), secrets: try KeychainSecretBox())
        let group = store.addGroup(name: "NVR")
        for channel in 1...8 {
            store.upsert(Camera(name: "NVR \(channel)", brand: .reolink, host: host, port: components.port ?? 554,
                                username: parsed.username, password: parsed.password, channel: channel, groupId: group.id))
        }
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let settings = AppSettings(defaults: defaults)
        settings.quality = .fluent
        settings.layoutId = "2x4"
        let model = LiveViewModel(store: store, settings: settings)
        model.setActive(true)
        defer { model.setActive(false) }

        XCTAssertEqual(model.tiles.count, 8)
        show(model.tiles)
        for tile in model.tiles {
            XCTAssertEqual(tile.player?.camera.id, tile.camera.id, "tile \(tile.slot) plays another camera")
            XCTAssertEqual(tile.player?.stream, .sub)
        }
        let allPlaying = await wait(for: { model.tiles.allSatisfy { $0.player?.hasPicture == true } }, timeout: 30)
        XCTAssertTrue(allPlaying, model.tiles.map { "\($0.camera.name): \(String(describing: $0.player?.status))" }.joined(separator: ", "))

        // 2x2: the first four cameras stay, with the same players; the others are released.
        let firstPlayers = model.tiles.prefix(4).map { $0.player }
        model.setLayout(LayoutCatalog.byId("2x2"))
        try? await Task.sleep(nanoseconds: 300_000_000)
        XCTAssertEqual(model.tiles.map(\.camera.name), ["NVR 1", "NVR 2", "NVR 3", "NVR 4"])
        XCTAssertTrue(zip(model.tiles.map(\.player), firstPlayers).allSatisfy { $0 === $1 }, "players were not reused")
        XCTAssertTrue(model.tiles.allSatisfy { $0.player?.hasPicture == true }, "reused players lost their picture")

        // Next page: cameras 5-8, each with its own new player, playing again.
        let started = Date()
        model.changePage(by: 1)
        try? await Task.sleep(nanoseconds: 300_000_000)
        XCTAssertLessThan(Date().timeIntervalSince(started), 1, "changing page blocked the interface")
        XCTAssertEqual(model.tiles.map(\.camera.name), ["NVR 5", "NVR 6", "NVR 7", "NVR 8"])
        show(model.tiles)
        for tile in model.tiles { XCTAssertEqual(tile.player?.camera.id, tile.camera.id) }
        let secondPagePlaying = await wait(for: { model.tiles.allSatisfy { $0.player?.hasPicture == true } }, timeout: 30)
        XCTAssertTrue(secondPagePlaying)

        // Full screen in Balanced quality switches the camera to its main stream.
        settings.quality = .balanced
        try? await Task.sleep(nanoseconds: 300_000_000)
        model.enterFullScreen(model.tiles[2])
        XCTAssertEqual(model.tiles.count, 1)
        XCTAssertEqual(model.tiles[0].camera.name, "NVR 7")
        XCTAssertEqual(model.tiles[0].player?.stream, .main)
        show(model.tiles)
        let mainPlaying = await wait(for: { model.tiles[0].player?.hasPicture == true }, timeout: 30)
        XCTAssertTrue(mainPlaying)
        model.exitFullScreen()
        XCTAssertEqual(model.page, 1)

        // Leaving the live view releases every player, and VLC finishes stopping them.
        model.setActive(false)
        XCTAssertTrue(model.tiles.allSatisfy { $0.player == nil })
        let allStopped = await wait(for: { VLCRetirement.count == 0 }, timeout: 15)
        XCTAssertTrue(allStopped, "\(VLCRetirement.count) players still stopping")
    }
}
