import Foundation

/// Why a stream is not playing, in terms a viewer can act on.
struct StreamFailure: Equatable, Sendable {
    enum Kind: Equatable, Sendable {
        /// Wrong username or password. Not retried, so the camera does not lock the account.
        case auth
        /// The camera answered but has no such stream (wrong channel or path).
        case notFound
        /// The camera refuses more viewers.
        case busy
        /// The address does not resolve.
        case unknownHost
        /// Camera offline, wrong address, or network down.
        case unreachable
        /// Connected, but no picture arrived in time.
        case noVideo
        /// Video is arriving, but too slowly to show a picture.
        case slow
        /// An NVR channel that accepts the connection but has never sent a picture: almost always
        /// a channel with no camera plugged in. Checked again only occasionally.
        case emptyChannel
        /// The picture stopped updating.
        case stalled
        /// The camera or NVR closed the session.
        case ended
        /// The camera has no address configured for this stream.
        case notConfigured
        /// The phone could not decode the stream.
        case decoder
        case other
    }

    let kind: Kind
    /// The RTSP status code the camera answered with, when there was one.
    var rtspStatus: Int?

    var message: String {
        switch kind {
        case .auth: "Wrong username or password"
        case .notFound: "Stream not found. Check the channel or URL"
        case .busy: "Camera busy (too many viewers)"
        case .unknownHost: "Unknown camera address"
        case .unreachable: "Camera unreachable"
        case .noVideo: "No video received"
        case .slow: "Video arriving too slowly"
        case .emptyChannel: "No camera on this channel"
        case .stalled: "Stream stalled"
        case .ended: "Stream closed by camera"
        case .notConfigured: "Stream address not set"
        case .decoder: "This stream cannot be decoded"
        case .other: rtspStatus.map { "Camera error \($0)" } ?? "Connection lost"
        }
    }

    /// Retrying will not help until the user changes something; retrying a wrong password can
    /// also lock the camera's account.
    var stopsRetrying: Bool { kind == .auth || kind == .notConfigured }

    /// Failures that will not fix themselves quickly; the camera is not hammered with retries.
    var retriesSlowly: Bool { kind == .notFound || kind == .emptyChannel }

    /// The failure for an RTSP status code from the camera.
    static func fromRtspStatus(_ code: Int) -> StreamFailure {
        switch code {
        case 401, 403: StreamFailure(kind: .auth, rtspStatus: code)
        case 404: StreamFailure(kind: .notFound, rtspStatus: code)
        case 453, 503: StreamFailure(kind: .busy, rtspStatus: code)
        default: StreamFailure(kind: .other, rtspStatus: code)
        }
    }

    /// Why no picture arrived within the stall timeout.
    ///
    /// - Parameters:
    ///   - wasPlaying: the stream had been showing a picture since it last connected
    ///   - hasEverPlayed: the stream showed a picture at some point since it was started
    ///   - isNvrChannel: the stream is a brand preset channel, as opposed to a custom URL
    ///   - mediaArrived: some video was received since the stream last connected
    static func noPicture(wasPlaying: Bool, hasEverPlayed: Bool, isNvrChannel: Bool, mediaArrived: Bool) -> Kind {
        if wasPlaying { return .stalled }
        if mediaArrived { return .slow }
        // An NVR accepts sessions on channels with no camera and then sends nothing at all.
        if !hasEverPlayed && isNvrChannel { return .emptyChannel }
        return .noVideo
    }
}
