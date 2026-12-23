import Combine
import SwiftUI
import UIKit

/// Shows the PIN screen while the app is locked, and a plain cover while the app is not active
/// (the app switcher's snapshot, Control Center), in a window of its own above every other window.
///
/// Drawing them inside the main window is not enough: a sheet (camera list, camera form, settings)
/// is presented above the main window's content, so it would stay visible and usable over a lock
/// screen drawn there.
@MainActor
final class PrivacyShield {
    private final class State: ObservableObject {
        @Published var isCovered = false
    }

    private let lock: AppLock
    private let state = State()
    private var window: UIWindow?
    private var observers: [NSObjectProtocol] = []
    private var lockSubscription: AnyCancellable?

    init(lock: AppLock) {
        self.lock = lock
        let center = NotificationCenter.default
        // Before the app switcher takes its snapshot.
        observers.append(center.addObserver(forName: UIApplication.willResignActiveNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.setCovered(true) }
        })
        observers.append(center.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.setCovered(false) }
        })
        observers.append(center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.lock.lockIfNeeded() }
        })
        lockSubscription = lock.$isLocked.sink { [weak self] _ in
            // @Published sends before the value is stored: read it on the next turn.
            DispatchQueue.main.async { self?.updateVisibility() }
        }
    }

    deinit {
        observers.forEach(NotificationCenter.default.removeObserver)
    }

    /// Creates the shield's window in the app's scene. Call once the main window exists.
    func attach(to scene: UIWindowScene) {
        guard window?.windowScene !== scene else { return }
        let window = UIWindow(windowScene: scene)
        window.windowLevel = .alert + 1
        window.overrideUserInterfaceStyle = .dark
        let host = UIHostingController(rootView: ShieldView(lock: lock, state: state))
        host.view.backgroundColor = .clear
        window.rootViewController = host
        self.window = window
        updateVisibility()
    }

    private func setCovered(_ covered: Bool) {
        state.isCovered = covered
        updateVisibility()
    }

    private func updateVisibility() {
        guard let window else { return }
        let show = lock.isLocked || state.isCovered
        if show {
            window.isHidden = false
            // Takes the keyboard from a text field of the window below.
            window.makeKey()
        } else if !window.isHidden {
            window.isHidden = true
            window.windowScene?.windows.first { $0 !== window && $0.windowLevel == .normal }?.makeKey()
        }
    }

    private struct ShieldView: View {
        @ObservedObject var lock: AppLock
        @ObservedObject var state: State

        var body: some View {
            if lock.isLocked {
                PinView(pins: lock.pins, flow: .unlock) { _ in lock.unlock() }
            } else if state.isCovered {
                Color.black.ignoresSafeArea()
                    .overlay(Image(systemName: "video.fill").font(.largeTitle).foregroundStyle(.secondary))
            }
        }
    }
}

/// Reports the window scene a view is shown in.
struct WindowSceneReader: UIViewRepresentable {
    let onScene: (UIWindowScene) -> Void

    func makeUIView(context: Context) -> ReaderView {
        let view = ReaderView()
        view.onScene = onScene
        view.isUserInteractionEnabled = false
        return view
    }

    func updateUIView(_ uiView: ReaderView, context: Context) {}

    final class ReaderView: UIView {
        var onScene: ((UIWindowScene) -> Void)?

        override func didMoveToWindow() {
            super.didMoveToWindow()
            if let scene = window?.windowScene { onScene?(scene) }
        }
    }
}
