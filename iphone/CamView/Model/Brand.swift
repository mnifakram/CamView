import Foundation

/// Which of the camera's two encoder outputs to play.
enum StreamKind: String, Sendable {
    /// Full resolution stream: sharp, but expensive to decode.
    case main
    /// Low resolution stream: cheap to decode, ideal for multi-camera grids.
    case sub

    var other: StreamKind { self == .main ? .sub : .main }
}

/// Camera vendor presets. Each preset knows the RTSP path of its main (high resolution) and
/// sub (low resolution) stream, so the user only has to type the IP address and credentials.
///
/// Channel numbers are 1-based, matching what the vendors show in their apps and NVR menus.
/// The ids are shared with the Android app, so camera files are interchangeable.
enum Brand: String, CaseIterable, Identifiable, Sendable {
    /// Reolink cameras, NVRs and Home Hubs: `/Preview_01_main`, `/Preview_01_sub`.
    case reolink
    /// Dahua and its OEMs (Amcrest, Lorex, ...). `unicast=true&proto=Onvif` selects Dahua's
    /// standard (ONVIF) RTSP mode; some Dahua NVRs refuse the plain form.
    case dahua
    /// Hikvision and its OEMs: `/Streaming/Channels/101` (main) and `/102` (sub).
    case hikvision
    /// Anything else: the user types the stream URLs.
    case custom

    var id: String { rawValue }

    var label: String {
        switch self {
        case .reolink: "Reolink"
        case .dahua: "Dahua / Amcrest"
        case .hikvision: "Hikvision"
        case .custom: "Other (custom RTSP URL)"
        }
    }

    /// Short name for list rows.
    var shortLabel: String {
        switch self {
        case .reolink: "Reolink"
        case .dahua: "Dahua"
        case .hikvision: "Hikvision"
        case .custom: "RTSP"
        }
    }

    var help: String {
        switch self {
        case .reolink:
            "Enable RTSP on the camera or NVR first (Network › Advanced › Port settings). For an NVR, enter the NVR address and the camera's channel; for a single camera, channel 1."
        case .dahua:
            "RTSP is on by default. For an NVR, enter the NVR address and the camera's channel; for a single camera, channel 1."
        case .hikvision:
            "For an NVR, enter the NVR address and the camera's channel; for a single camera, channel 1."
        case .custom:
            "Enter the stream URLs from your camera's manual. Credentials typed in the URL are moved to the fields below."
        }
    }

    /// Path (with query) of the stream, or nil when the brand has no preset.
    func streamPath(_ kind: StreamKind, channel: Int) -> String? {
        switch self {
        case .reolink:
            let suffix = kind == .main ? "main" : "sub"
            // POSIX locale: an Arabic or Persian locale would otherwise format non-ASCII digits.
            return String(format: "/Preview_%02d_%@", locale: Locale(identifier: "en_US_POSIX"), channel, suffix)
        case .dahua:
            let subtype = kind == .main ? 0 : 1
            return "/cam/realmonitor?channel=\(channel)&subtype=\(subtype)&unicast=true&proto=Onvif"
        case .hikvision:
            let stream = kind == .main ? 1 : 2
            return "/Streaming/Channels/\(channel * 100 + stream)"
        case .custom:
            return nil
        }
    }

    static func fromId(_ id: String?) -> Brand {
        id.flatMap(Brand.init(rawValue:)) ?? .custom
    }
}
