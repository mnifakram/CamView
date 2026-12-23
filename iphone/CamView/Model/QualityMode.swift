import Foundation

/// The user-facing trade-off between smoothness, resource use and picture quality.
///
/// Decoding is by far the most expensive thing the app does, so the main lever is which of the
/// camera's two streams is decoded: the sub stream (typically 640x360) costs a fraction of the
/// main stream (1080p to 4K). The buffer trades latency against tolerance to network jitter.
enum QualityMode: String, CaseIterable, Identifiable, Sendable {
    case fluent
    case balanced
    case clear

    var id: String { rawValue }

    var label: String {
        switch self {
        case .fluent: "Fluent"
        case .balanced: "Balanced"
        case .clear: "Clear"
        }
    }

    var description: String {
        switch self {
        case .fluent: "Low-resolution streams everywhere and the shortest delay. Uses the least battery, CPU and data."
        case .balanced: "Low resolution in multi-camera views, full resolution when one camera fills the screen."
        case .clear: "Full resolution everywhere with a larger buffer. Uses the most battery and data."
        }
    }

    /// Video the player buffers before showing it (VLC's network caching).
    var bufferMs: Int {
        switch self {
        case .fluent: 500
        case .balanced: 1_000
        case .clear: 1_800
        }
    }

    /// Which stream to request for a tile, given how many tiles share the screen.
    func preferredStream(tilesOnScreen: Int) -> StreamKind {
        switch self {
        case .fluent: .sub
        case .balanced: tilesOnScreen <= 1 ? .main : .sub
        case .clear: .main
        }
    }

    static func fromId(_ id: String?) -> QualityMode {
        id.flatMap(QualityMode.init(rawValue:)) ?? .balanced
    }
}

/// How video is fitted into a tile whose shape differs from the camera's.
enum ScaleMode: String, CaseIterable, Identifiable, Sendable {
    case fit
    case stretch

    var id: String { rawValue }

    var label: String {
        switch self {
        case .fit: "Keep aspect ratio"
        case .stretch: "Stretch to fill tile"
        }
    }

    static func fromId(_ id: String?) -> ScaleMode {
        id.flatMap(ScaleMode.init(rawValue:)) ?? .fit
    }
}
