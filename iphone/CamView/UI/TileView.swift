import SwiftUI
import UIKit

/// Hosts a player's video view. The same view moves to another tile when its camera does.
struct VideoSurface: UIViewRepresentable {
    let player: CameraPlayer

    func makeUIView(context: Context) -> ContainerView { ContainerView() }

    func updateUIView(_ container: ContainerView, context: Context) {
        container.show(player.videoView)
    }

    static func dismantleUIView(_ container: ContainerView, coordinator: ()) {
        container.show(nil)
    }

    final class ContainerView: UIView {
        private weak var hosted: UIView?

        override init(frame: CGRect) {
            super.init(frame: frame)
            backgroundColor = .black
            clipsToBounds = true
            isUserInteractionEnabled = false
        }

        required init?(coder: NSCoder) { fatalError("not used from storyboards") }

        func show(_ view: UIView?) {
            guard hosted !== view else { return }
            if hosted?.superview === self { hosted?.removeFromSuperview() }
            hosted = view
            guard let view else { return }
            view.removeFromSuperview()
            view.frame = bounds
            view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            addSubview(view)
        }
    }
}

/// One camera on the live view: its video, name, stream badge and connection status.
struct TileView: View {
    let tile: LiveViewModel.Tile
    let showNames: Bool
    /// A small tile (many-camera layouts on a phone): smaller labels so they cover less of the picture.
    let isCompact: Bool
    let isMoving: Bool
    let isMoveTarget: Bool

    var body: some View {
        ZStack {
            Color.black
            if let player = tile.player {
                VideoSurface(player: player)
                PlayerStatusOverlay(player: player, isCompact: isCompact)
            } else if tile.camera.resolveStream(.sub) == nil {
                Text(StreamFailure(kind: .notConfigured).message).statusStyle(isCompact: isCompact)
            }
            VStack {
                HStack {
                    Spacer()
                    if let player = tile.player {
                        Text(player.stream == .main ? "HD" : "SD")
                            .font(isCompact ? .system(size: 8, weight: .bold) : .caption2.weight(.bold))
                            .padding(.horizontal, isCompact ? 3 : 5)
                            .padding(.vertical, isCompact ? 1 : 2)
                            .background(.black.opacity(0.55), in: RoundedRectangle(cornerRadius: 4))
                            .foregroundStyle(.white.opacity(0.85))
                    }
                }
                Spacer()
                if showNames {
                    HStack {
                        Text("\(tile.index + 1) · \(tile.camera.name)")
                            .font(isCompact ? .system(size: 9, weight: .semibold) : .caption.weight(.semibold))
                            .lineLimit(1)
                            .padding(.horizontal, isCompact ? 3 : 6)
                            .padding(.vertical, isCompact ? 1 : 3)
                            .background(.black.opacity(0.55), in: RoundedRectangle(cornerRadius: 4))
                            .foregroundStyle(.white)
                        Spacer(minLength: 0)
                    }
                }
            }
            .padding(isCompact ? 2 : 5)
        }
        .overlay {
            if isMoving {
                Rectangle().strokeBorder(Color.accentColor, lineWidth: 3)
            } else if isMoveTarget {
                Rectangle().strokeBorder(.white.opacity(0.5), style: StrokeStyle(lineWidth: 1.5, dash: [6, 4]))
            } else {
                Rectangle().strokeBorder(.white.opacity(0.08), lineWidth: 0.5)
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(tile.index + 1), \(tile.camera.name)")
    }
}

/// The black shutter and status text over a tile until its picture shows, and after it fails.
private struct PlayerStatusOverlay: View {
    @ObservedObject var player: CameraPlayer
    let isCompact: Bool

    var body: some View {
        if !player.hasPicture || isFailure {
            ZStack {
                if !player.hasPicture { Color.black }
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    Text(text(now: context.date)).statusStyle(isCompact: isCompact)
                }
            }
        }
    }

    private var isFailure: Bool {
        switch player.status {
        case .retrying, .stopped: true
        default: false
        }
    }

    private func text(now: Date) -> String {
        switch player.status {
        case .connecting, .playing:
            return "Connecting…"
        case let .retrying(failure, at):
            let seconds = max(Int(at.timeIntervalSince(now).rounded(.up)), 0)
            if seconds == 0 { return "\(failure.message)\nReconnecting…" }
            return failure.retriesSlowly ? "\(failure.message)\nChecking again in \(seconds) s" : "\(failure.message)\nRetrying in \(seconds) s"
        case let .stopped(failure):
            return "\(failure.message)\nTouch and hold, then choose Reconnect"
        }
    }
}

private extension View {
    func statusStyle(isCompact: Bool = false) -> some View {
        font(isCompact ? .system(size: 10) : .footnote)
            .multilineTextAlignment(.center)
            .foregroundStyle(.white.opacity(0.8))
            .minimumScaleFactor(0.8)
            .padding(isCompact ? 3 : 8)
    }
}
