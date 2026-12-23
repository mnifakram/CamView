import CryptoKit
import Foundation
import Network

/// Asks a camera, with one RTSP DESCRIBE, why a stream does not play: VLC only reports that it
/// failed, but the viewer needs to know whether the password is wrong (which must not be retried,
/// or the camera may lock the account), the channel does not exist, or the camera is unreachable.
enum RtspProbe {
    private static let timeout: TimeInterval = 6
    private static let userAgent = "CamView"

    /// The failure explaining why `url` (with credentials) does not play, or nil when the camera
    /// accepts the request, so the problem is the video itself.
    static func diagnose(_ url: String) async -> StreamFailure? {
        let parsed = RtspUrl.parse(url)
        guard let components = URLComponents(string: parsed.url), let host = components.host, !host.isEmpty else {
            return StreamFailure(kind: .notFound)
        }
        let secure = components.scheme?.lowercased() == "rtsps"
        let port = components.port ?? (secure ? 322 : RtspUrl.defaultPort)
        let session = Session(host: host, port: port, secure: secure)
        defer { session.cancel() }
        do {
            var response = try await session.describe(parsed.url, authorization: nil, cseq: 1)
            if response.status == 401, !parsed.username.isEmpty || !parsed.password.isEmpty,
               let challenge = response.header("WWW-Authenticate") {
                let auth = authorization(challenge: challenge, url: parsed.url, username: parsed.username, password: parsed.password)
                response = try await session.describe(parsed.url, authorization: auth, cseq: 2)
            }
            switch response.status {
            case 200: return nil
            case 0: return StreamFailure(kind: .other)
            default: return StreamFailure.fromRtspStatus(response.status)
            }
        } catch let error as NWError {
            if case .dns = error { return StreamFailure(kind: .unknownHost) }
            return StreamFailure(kind: .unreachable)
        } catch {
            return StreamFailure(kind: .unreachable)
        }
    }

    /// The `Authorization` header answering a Basic or Digest challenge (RFC 2617, MD5).
    static func authorization(challenge: String, url: String, username: String, password: String) -> String {
        let trimmed = challenge.trimmingCharacters(in: .whitespaces)
        if trimmed.lowercased().hasPrefix("basic") {
            return "Basic " + Data("\(username):\(password)".utf8).base64EncodedString()
        }
        let params = digestParameters(trimmed)
        let realm = params["realm"] ?? ""
        let nonce = params["nonce"] ?? ""
        let ha1 = md5("\(username):\(realm):\(password)")
        let ha2 = md5("DESCRIBE:\(url)")
        let response = md5("\(ha1):\(nonce):\(ha2)")
        return "Digest username=\"\(username)\", realm=\"\(realm)\", nonce=\"\(nonce)\", uri=\"\(url)\", response=\"\(response)\""
    }

    /// The `key="value"` pairs of a Digest challenge.
    static func digestParameters(_ challenge: String) -> [String: String] {
        var result: [String: String] = [:]
        let body = challenge.drop { !$0.isWhitespace }
        let pattern = #/([A-Za-z]+)\s*=\s*(?:"([^"]*)"|([^,\s]+))/#
        for match in body.matches(of: pattern) {
            result[String(match.1).lowercased()] = String(match.2 ?? match.3 ?? "")
        }
        return result
    }

    private static func md5(_ text: String) -> String {
        Insecure.MD5.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    struct Response {
        let status: Int
        let headers: [(String, String)]

        func header(_ name: String) -> String? {
            headers.first { $0.0.caseInsensitiveCompare(name) == .orderedSame }?.1
        }

        /// Parses the status line and headers of an RTSP response; nil until they are complete.
        static func parse(_ data: Data) -> Response? {
            guard let end = data.range(of: Data("\r\n\r\n".utf8)),
                  let text = String(data: data[..<end.lowerBound], encoding: .utf8) else { return nil }
            let lines = text.components(separatedBy: "\r\n")
            let statusParts = lines[0].split(separator: " ")
            guard statusParts.count >= 2, statusParts[0].hasPrefix("RTSP/"), let status = Int(statusParts[1]) else {
                return Response(status: 0, headers: [])
            }
            let headers = lines.dropFirst().compactMap { line -> (String, String)? in
                guard let colon = line.firstIndex(of: ":") else { return nil }
                return (String(line[..<colon]).trimmingCharacters(in: .whitespaces),
                        String(line[line.index(after: colon)...]).trimmingCharacters(in: .whitespaces))
            }
            return Response(status: status, headers: headers)
        }
    }

    /// One TCP (or TLS) connection to the camera, used for at most two requests.
    private final class Session: @unchecked Sendable {
        private let connection: NWConnection
        private let queue = DispatchQueue(label: "RtspProbe")
        private var ready = false

        init(host: String, port: Int, secure: Bool) {
            let parameters: NWParameters = secure ? .tls : .tcp
            connection = NWConnection(host: NWEndpoint.Host(host), port: NWEndpoint.Port(integerLiteral: UInt16(clamping: port)), using: parameters)
        }

        func cancel() { connection.cancel() }

        /// Sends one DESCRIBE and reads its answer. The connection is cancelled if the camera takes
        /// longer than the timeout, which also ends any pending read.
        func describe(_ url: String, authorization: String?, cseq: Int) async throws -> Response {
            let watchdog = DispatchWorkItem { [connection] in connection.cancel() }
            queue.asyncAfter(deadline: .now() + timeout, execute: watchdog)
            defer { watchdog.cancel() }
            if !ready {
                try await start()
                ready = true
            }
            var request = "DESCRIBE \(url) RTSP/1.0\r\nCSeq: \(cseq)\r\nAccept: application/sdp\r\nUser-Agent: \(userAgent)\r\n"
            if let authorization { request += "Authorization: \(authorization)\r\n" }
            request += "\r\n"
            try await send(Data(request.utf8))
            return try await receiveResponse()
        }

        private func start() async throws {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                // Called on `queue` only, so the flag needs no lock.
                let once = Once()
                connection.stateUpdateHandler = { state in
                    switch state {
                    case .ready:
                        if once.claim() { continuation.resume() }
                    case .failed(let error), .waiting(let error):
                        if once.claim() { continuation.resume(throwing: error) }
                    case .cancelled:
                        if once.claim() { continuation.resume(throwing: NWError.posix(.ECANCELED)) }
                    default:
                        break
                    }
                }
                connection.start(queue: queue)
            }
        }

        private func send(_ data: Data) async throws {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                connection.send(content: data, completion: .contentProcessed { error in
                    if let error { continuation.resume(throwing: error) } else { continuation.resume() }
                })
            }
        }

        /// Reads until the headers are complete, then skips the body (an SDP description).
        private func receiveResponse() async throws -> Response {
            var buffer = Data()
            while true {
                let chunk: Data = try await withCheckedThrowingContinuation { continuation in
                    connection.receive(minimumIncompleteLength: 1, maximumLength: 16_384) { data, _, isComplete, error in
                        if let error { continuation.resume(throwing: error) } else if let data, !data.isEmpty { continuation.resume(returning: data) } else if isComplete { continuation.resume(throwing: NWError.posix(.ECONNRESET)) } else { continuation.resume(returning: Data()) }
                    }
                }
                buffer.append(chunk)
                if let response = Response.parse(buffer) {
                    if let length = response.header("Content-Length").flatMap(Int.init), length > 0,
                       let headerEnd = buffer.range(of: Data("\r\n\r\n".utf8)) {
                        var remaining = length - (buffer.count - headerEnd.upperBound)
                        while remaining > 0 {
                            let body: Data = try await withCheckedThrowingContinuation { continuation in
                                connection.receive(minimumIncompleteLength: 1, maximumLength: remaining) { data, _, _, error in
                                    if let error { continuation.resume(throwing: error) } else { continuation.resume(returning: data ?? Data()) }
                                }
                            }
                            if body.isEmpty { break }
                            remaining -= body.count
                        }
                    }
                    return response
                }
                if buffer.count > 65_536 { return Response(status: 0, headers: []) }
            }
        }
    }

    /// True the first time only; used from one serial queue.
    private final class Once: @unchecked Sendable {
        private var claimed = false

        func claim() -> Bool {
            if claimed { return false }
            claimed = true
            return true
        }
    }
}
