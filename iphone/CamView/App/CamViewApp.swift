import SwiftUI

@main
struct CamViewApp: App {
    @StateObject private var environment = AppEnvironment()

    var body: some Scene {
        WindowGroup {
            RootView(environment: environment)
        }
    }
}

/// The app's long-lived objects.
@MainActor
final class AppEnvironment: ObservableObject {
    let settings = AppSettings()
    let lock: AppLock
    let shield: PrivacyShield
    /// Nil when the camera list cannot be opened at all (no Keychain access).
    let store: CameraStore?
    let live: LiveViewModel?
    let startupError: String?

    init() {
        FreshInstall.clearLeftovers()
        lock = AppLock()
        shield = PrivacyShield(lock: lock)
        do {
            let store = try CameraStore.standard()
            self.store = store
            live = LiveViewModel(store: store, settings: settings)
            startupError = nil
        } catch {
            store = nil
            live = nil
            startupError = "The camera list could not be opened: \(error.localizedDescription)"
        }
    }
}

struct RootView: View {
    let environment: AppEnvironment
    @ObservedObject private var lock: AppLock
    @Environment(\.scenePhase) private var scenePhase

    init(environment: AppEnvironment) {
        self.environment = environment
        lock = environment.lock
    }

    var body: some View {
        Group {
            if lock.isLocked {
                // Nothing of the cameras exists while locked: the sheets close and every player stops.
                // The PIN screen itself is drawn by the privacy shield, above everything.
                Color.black.ignoresSafeArea()
            } else if let store = environment.store, let live = environment.live {
                LiveView(model: live, store: store, settings: environment.settings, isForeground: scenePhase != .background)
                    .environmentObject(environment.settings)
                    .environmentObject(environment.lock)
            } else {
                Text(environment.startupError ?? "")
                    .multilineTextAlignment(.center)
                    .padding()
            }
        }
        .background(WindowSceneReader { environment.shield.attach(to: $0) })
    }
}
