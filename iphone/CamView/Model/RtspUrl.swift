import Foundation

/// Builds and parses RTSP URLs.
///
/// Credentials are always kept out of stored URLs and injected (percent-encoded) only when a URL is
/// handed to the player, so passwords containing `@`, `:`, `/` or `#` work and are never shown on
/// screen.
enum RtspUrl {
    static let defaultPort = 554

    /// A URL split into its credentials and the credential-free remainder.
    struct Parsed: Equatable {
        let url: String
        let username: String
        let password: String
    }

    static func build(host: String, port: Int, pathAndQuery: String, username: String, password: String) -> String {
        let hostPart = host.contains(":") && !host.hasPrefix("[") ? "[\(host)]" : host
        let portPart = port == defaultPort ? "" : ":\(port)"
        let path = pathAndQuery.hasPrefix("/") ? pathAndQuery : "/\(pathAndQuery)"
        return "rtsp://\(userInfo(username, password))\(hostPart)\(portPart)\(path)"
    }

    /// Adds credentials to a credential-free `rtsp://` or `rtsps://` URL.
    static func withCredentials(_ url: String, username: String, password: String) -> String {
        guard let schemeEnd = url.range(of: "://") else { return url }
        return String(url[..<schemeEnd.upperBound]) + userInfo(username, password) + String(url[schemeEnd.upperBound...])
    }

    /// Splits credentials out of a URL the user typed or pasted, such as
    /// `rtsp://admin:p@ss@192.168.1.10:554/stream`. The last `@` ends the user info, so an unencoded
    /// `@` or `/` in a password is handled (camera stream paths never contain `@`).
    /// Percent-encoded credentials are decoded.
    static func parse(_ input: String) -> Parsed {
        let url = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let schemeEnd = url.range(of: "://") else { return Parsed(url: url, username: "", password: "") }
        let rest = url[schemeEnd.upperBound...]
        guard let at = rest.lastIndex(of: "@") else { return Parsed(url: url, username: "", password: "") }
        let userInfo = rest[..<at]
        let user: Substring
        let pass: Substring
        if let colon = userInfo.firstIndex(of: ":") {
            user = userInfo[..<colon]
            pass = userInfo[userInfo.index(after: colon)...]
        } else {
            user = userInfo
            pass = ""
        }
        let clean = String(url[..<schemeEnd.upperBound]) + String(rest[rest.index(after: at)...])
        return Parsed(url: clean, username: percentDecode(String(user)), password: percentDecode(String(pass)))
    }

    static func isRtsp(_ url: String) -> Bool {
        let lower = url.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        for scheme in ["rtsp://", "rtsps://"] where lower.hasPrefix(scheme) {
            return lower.count > scheme.count
        }
        return false
    }

    /// Replaces the password in a URL with asterisks, for display.
    static func redact(_ url: String) -> String {
        let parsed = parse(url)
        if parsed.username.isEmpty && parsed.password.isEmpty { return url }
        guard let schemeEnd = parsed.url.range(of: "://") else { return parsed.url }
        let secret = parsed.password.isEmpty ? "" : ":****"
        return String(parsed.url[..<schemeEnd.upperBound]) + parsed.username + secret + "@" + String(parsed.url[schemeEnd.upperBound...])
    }

    private static func userInfo(_ username: String, _ password: String) -> String {
        switch (username.isEmpty, password.isEmpty) {
        case (true, true): ""
        case (_, true): "\(percentEncode(username))@"
        default: "\(percentEncode(username)):\(percentEncode(password))@"
        }
    }

    /// RFC 3986 percent-encoding that keeps only unreserved characters.
    static func percentEncode(_ value: String) -> String {
        var out = ""
        for byte in value.utf8 {
            let scalar = Unicode.Scalar(byte)
            if (byte < 0x80) && (CharacterSet.alphanumerics.contains(scalar) || "-._~".unicodeScalars.contains(scalar)) {
                out.unicodeScalars.append(scalar)
            } else {
                out += String(format: "%%%02X", byte)
            }
        }
        return out
    }

    static func percentDecode(_ value: String) -> String {
        guard value.contains("%") else { return value }
        var bytes: [UInt8] = []
        let chars = Array(value.utf8)
        var i = 0
        while i < chars.count {
            if chars[i] == UInt8(ascii: "%"), i + 2 < chars.count,
               let hi = hexValue(chars[i + 1]), let lo = hexValue(chars[i + 2]) {
                bytes.append(hi << 4 | lo)
                i += 3
            } else {
                bytes.append(chars[i])
                i += 1
            }
        }
        return String(decoding: bytes, as: UTF8.self)
    }

    private static func hexValue(_ c: UInt8) -> UInt8? {
        switch c {
        case UInt8(ascii: "0")...UInt8(ascii: "9"): c - UInt8(ascii: "0")
        case UInt8(ascii: "a")...UInt8(ascii: "f"): c - UInt8(ascii: "a") + 10
        case UInt8(ascii: "A")...UInt8(ascii: "F"): c - UInt8(ascii: "A") + 10
        default: nil
        }
    }
}

/// Checks on the address typed for a camera: an IPv4 address on the number pad, or a host name.
enum HostAddress {
    /// True for a dotted IPv4 address such as 192.168.1.64: four numbers from 0 to 255, without leading zeros.
    static func isIpv4(_ text: String) -> Bool {
        let parts = text.split(separator: ".", omittingEmptySubsequences: false)
        return parts.count == 4 && parts.allSatisfy { part in
            !part.isEmpty && part.count <= 3 && part.allSatisfy(\.isASCIIDigit)
                && !(part.count > 1 && part.hasPrefix("0")) && Int(part)! <= 255
        }
    }

    /// True when `text` cannot be typed on the number pad, so it is edited as a host name.
    static func needsLetters(_ text: String) -> Bool {
        text.contains { !$0.isASCIIDigit && $0 != "." }
    }
}

extension Character {
    var isASCIIDigit: Bool { ("0"..."9").contains(self) }
}
