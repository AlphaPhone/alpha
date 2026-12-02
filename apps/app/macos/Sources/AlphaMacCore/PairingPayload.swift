import AppKit
import CoreImage
import CoreImage.CIFilterBuiltins
import Darwin
import Foundation
import Security

/// Cryptographically secure 256-bit bearer token generator and constant-time comparator.
public enum TokenGenerator {
    /// Generates a 256-bit (32-byte) random URL-safe bearer token (43 ASCII chars).
    public static func generateBearerToken(byteCount: Int = 32) -> String {
        let count = max(byteCount, 32)
        var bytes = [UInt8](repeating: 0, count: count)
        let status = SecRandomCopyBytes(kSecRandomDefault, count, &bytes)
        if status != errSecSuccess {
            for i in 0..<count {
                bytes[i] = UInt8.random(in: 0...255)
            }
        }
        return Data(bytes)
            .base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    /// Constant-time string comparison over UTF-8 bytes to prevent timing side-channels.
    public static func constantTimeEquals(_ lhs: String, _ rhs: String) -> Bool {
        let lhsBytes = Array(lhs.utf8)
        let rhsBytes = Array(rhs.utf8)
        let maxLen = max(lhsBytes.count, rhsBytes.count)
        var diff: UInt8 = lhsBytes.count == rhsBytes.count ? 0 : 1
        for i in 0..<maxLen {
            let a: UInt8 = i < lhsBytes.count ? lhsBytes[i] : 0
            let b: UInt8 = i < rhsBytes.count ? rhsBytes[i] : 0
            diff |= (a ^ b)
        }
        return diff == 0 && !lhsBytes.isEmpty
    }
}

/// Errors thrown when parsing an `alpha-pair://v1` pairing URL.
public enum PairingPayloadError: Error, Equatable, LocalizedError {
    case invalidURL
    case unsupportedScheme(String?)
    case unsupportedVersion(String?)
    case missingField(String)
    case invalidEndpointURL(String)

    public var errorDescription: String? {
        switch self {
        case .invalidURL:
            return "Invalid pairing URL."
        case let .unsupportedScheme(scheme):
            return "Unsupported pairing scheme: \(scheme ?? "nil")."
        case let .unsupportedVersion(version):
            return "Unsupported pairing version: \(version ?? "nil")."
        case let .missingField(field):
            return "Missing required pairing field: \(field)."
        case let .invalidEndpointURL(url):
            return "Invalid pairing endpoint URL: \(url)."
        }
    }
}

/// Pairing payload shared between `AlphaMac` (QR generator) and `AlphaPhone` iOS (QR scanner).
/// Wire format: `alpha-pair://v1?url=<http(s)://host:port>&token=<bearer>&name=<macName>`
public struct PairingPayload: Equatable, Hashable, Codable, Sendable {
    public static let scheme = "alpha-pair"
    public static let versionHost = "v1"

    public let version: Int
    public let url: String
    public let token: String
    public let name: String

    public init(url: String, token: String, name: String, version: Int = 1) {
        self.version = version
        self.url = url.trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        self.token = token.trimmingCharacters(in: .whitespacesAndNewlines)
        self.name = name.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Encode this payload into a canonical `alpha-pair://v1?url=...&token=...&name=...` URL.
    public func toURL() -> URL? {
        guard version == 1, !url.isEmpty, !token.isEmpty, !name.isEmpty else {
            return nil
        }
        var components = URLComponents()
        components.scheme = Self.scheme
        components.host = Self.versionHost
        components.queryItems = [
            URLQueryItem(name: "url", value: url),
            URLQueryItem(name: "token", value: token),
            URLQueryItem(name: "name", value: name),
        ]
        return components.url
    }

    public func toURLString() -> String? {
        toURL()?.absoluteString
    }

    /// Decode an `alpha-pair://v1` URL string back into a validated `PairingPayload`.
    public static func parse(urlString: String) throws -> PairingPayload {
        guard let parsed = URL(string: urlString.trimmingCharacters(in: .whitespacesAndNewlines)) else {
            throw PairingPayloadError.invalidURL
        }
        return try parse(url: parsed)
    }

    /// Decode an `alpha-pair://v1` URL back into a validated `PairingPayload`.
    public static func parse(url: URL) throws -> PairingPayload {
        guard url.scheme?.lowercased() == Self.scheme else {
            throw PairingPayloadError.unsupportedScheme(url.scheme)
        }
        guard url.host?.lowercased() == Self.versionHost else {
            throw PairingPayloadError.unsupportedVersion(url.host)
        }
        guard let components = URLComponents(url: url, resolvingAgainstBaseURL: false) else {
            throw PairingPayloadError.invalidURL
        }
        let queryItems = components.queryItems ?? []
        func value(for key: String) -> String? {
            queryItems.first(where: { $0.name == key })?.value?.trimmingCharacters(in: .whitespacesAndNewlines)
        }

        guard let endpoint = value(for: "url"), !endpoint.isEmpty else {
            throw PairingPayloadError.missingField("url")
        }
        guard let endpointURL = URL(string: endpoint),
              let endpointScheme = endpointURL.scheme?.lowercased(),
              endpointScheme == "http" || endpointScheme == "https",
              let endpointHost = endpointURL.host,
              !endpointHost.isEmpty else {
            throw PairingPayloadError.invalidEndpointURL(endpoint)
        }
        guard let token = value(for: "token"), !token.isEmpty else {
            throw PairingPayloadError.missingField("token")
        }
        guard let name = value(for: "name"), !name.isEmpty else {
            throw PairingPayloadError.missingField("name")
        }

        return PairingPayload(url: endpoint, token: token, name: name, version: 1)
    }
}

/// Classification of the detected host network address for LAN/Tailscale pairing.
public enum HostAddressKind: String, Equatable, Sendable {
    case tailscale
    case lan
    case loopback

    public var displayLabel: String {
        switch self {
        case .tailscale: return "Tailscale"
        case .lan: return "Local LAN"
        case .loopback: return "Loopback"
        }
    }
}

/// A single active IPv4 interface candidate discovered via `getifaddrs`.
public struct NetworkInterfaceAddress: Equatable, Hashable, Sendable {
    public let interfaceName: String
    public let address: String
    public let isLoopback: Bool

    public init(interfaceName: String, address: String, isLoopback: Bool = false) {
        self.interfaceName = interfaceName
        self.address = address
        self.isLoopback = isLoopback
    }

    public var isTailscale: Bool {
        NetworkAddressDetector.isTailscaleCGNAT(address)
    }

    public var isLinkLocal: Bool {
        address.hasPrefix("169.254.")
    }

    public var isPrivateLAN: Bool {
        NetworkAddressDetector.isPrivateLAN(address)
    }
}

/// Result of selecting the best reachable address for pairing.
public struct DetectedHostAddress: Equatable, Sendable {
    public let address: String
    public let kind: HostAddressKind
    public let interfaceName: String?

    public init(address: String, kind: HostAddressKind, interfaceName: String?) {
        self.address = address
        self.kind = kind
        self.interfaceName = interfaceName
    }
}

/// Detects the best IPv4 address for iOS pairing:
/// 1. Tailscale CGNAT (`100.64.0.0/10`, preferring `utun*`)
/// 2. Primary LAN IPv4 (`en0`)
/// 3. Other active `en*` private LAN IPv4
/// 4. Any non-loopback, non-link-local IPv4
/// 5. Loopback fallback (`127.0.0.1`)
public enum NetworkAddressDetector {
    /// Returns true when `ipv4` falls within Tailscale's CGNAT block `100.64.0.0/10` (`100.64.0.0` - `100.127.255.255`).
    public static func isTailscaleCGNAT(_ ipv4: String) -> Bool {
        guard let octets = parseIPv4Octets(ipv4) else { return false }
        return octets[0] == 100 && octets[1] >= 64 && octets[1] <= 127
    }

    /// Returns true for RFC1918 private LAN addresses (`10/8`, `172.16/12`, `192.168/16`).
    public static func isPrivateLAN(_ ipv4: String) -> Bool {
        guard let octets = parseIPv4Octets(ipv4) else { return false }
        if octets[0] == 10 { return true }
        if octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31 { return true }
        if octets[0] == 192 && octets[1] == 168 { return true }
        return false
    }

    /// Pure deterministic selector over enumerated interface candidates (used directly in unit tests).
    public static func selectBestAddress(from candidates: [NetworkInterfaceAddress]) -> DetectedHostAddress {
        let usable = candidates.filter { !$0.isLoopback && !$0.address.hasPrefix("127.") && !$0.isLinkLocal }

        // 1. Prefer Tailscale 100.64.0.0/10 (utun* first, then any other interface carrying Tailscale CGNAT).
        let tailscaleCandidates = usable.filter { $0.isTailscale }
        if let utunTailscale = tailscaleCandidates
            .filter({ $0.interfaceName.hasPrefix("utun") })
            .sorted(by: { $0.interfaceName < $1.interfaceName })
            .first {
            return DetectedHostAddress(address: utunTailscale.address, kind: .tailscale, interfaceName: utunTailscale.interfaceName)
        }
        if let anyTailscale = tailscaleCandidates.sorted(by: { $0.interfaceName < $1.interfaceName }).first {
            return DetectedHostAddress(address: anyTailscale.address, kind: .tailscale, interfaceName: anyTailscale.interfaceName)
        }

        // 2. Primary Wi-Fi/Ethernet interface `en0`.
        if let en0 = usable.first(where: { $0.interfaceName == "en0" }) {
            return DetectedHostAddress(address: en0.address, kind: .lan, interfaceName: en0.interfaceName)
        }

        // 3. Other `en*` interfaces with private LAN IPv4.
        if let otherEnPrivate = usable
            .filter({ $0.interfaceName.hasPrefix("en") && $0.isPrivateLAN })
            .sorted(by: { $0.interfaceName < $1.interfaceName })
            .first {
            return DetectedHostAddress(address: otherEnPrivate.address, kind: .lan, interfaceName: otherEnPrivate.interfaceName)
        }

        // 4. Any other `en*` or non-loopback IPv4.
        if let otherEn = usable
            .filter({ $0.interfaceName.hasPrefix("en") })
            .sorted(by: { $0.interfaceName < $1.interfaceName })
            .first {
            return DetectedHostAddress(address: otherEn.address, kind: .lan, interfaceName: otherEn.interfaceName)
        }

        if let fallback = usable.sorted(by: { $0.interfaceName < $1.interfaceName }).first {
            return DetectedHostAddress(address: fallback.address, kind: .lan, interfaceName: fallback.interfaceName)
        }

        return DetectedHostAddress(address: "127.0.0.1", kind: .loopback, interfaceName: "lo0")
    }

    /// Enumerate live UP IPv4 addresses on this Mac using `getifaddrs`.
    public static func enumerateIPv4Addresses() -> [NetworkInterfaceAddress] {
        var ifaddrPointer: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddrPointer) == 0, let firstAddr = ifaddrPointer else {
            return []
        }
        defer { freeifaddrs(ifaddrPointer) }

        var results: [NetworkInterfaceAddress] = []
        var cursor: UnsafeMutablePointer<ifaddrs>? = firstAddr
        while let current = cursor {
            let interface = current.pointee
            let flags = Int32(interface.ifa_flags)
            let isUp = (flags & IFF_UP) != 0
            let isRunning = (flags & IFF_RUNNING) != 0
            let isLoopback = (flags & IFF_LOOPBACK) != 0

            if isUp, isRunning, let addr = interface.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET) {
                var hostBuffer = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                let rc = getnameinfo(
                    addr,
                    socklen_t(addr.pointee.sa_len),
                    &hostBuffer,
                    socklen_t(hostBuffer.count),
                    nil,
                    0,
                    NI_NUMERICHOST
                )
                if rc == 0 {
                    let ip = String(cString: hostBuffer)
                    let name = String(cString: interface.ifa_name)
                    results.append(NetworkInterfaceAddress(interfaceName: name, address: ip, isLoopback: isLoopback))
                }
            }
            cursor = interface.ifa_next
        }
        return results
    }

    /// Detect the best live pairing host address on this Mac right now.
    public static func detectBestHostAddress() -> DetectedHostAddress {
        selectBestAddress(from: enumerateIPv4Addresses())
    }

    private static func parseIPv4Octets(_ ipv4: String) -> [Int]? {
        let parts = ipv4.split(separator: ".")
        guard parts.count == 4 else { return nil }
        var octets: [Int] = []
        octets.reserveCapacity(4)
        for part in parts {
            guard let value = Int(part), value >= 0, value <= 255 else { return nil }
            octets.append(value)
        }
        return octets
    }
}

/// CoreImage QR code generator producing crisp pixel-aligned `CGImage` and `NSImage` outputs.
public enum QRCodeGenerator {
    private static let sharedContext = CIContext(options: [.useSoftwareRenderer: false])

    public static func generateCGImage(
        from payload: String,
        scale: CGFloat = 10,
        correctionLevel: String = "M"
    ) -> CGImage? {
        guard !payload.isEmpty, let data = payload.data(using: .utf8) else {
            return nil
        }
        let filter = CIFilter.qrCodeGenerator()
        filter.message = data
        filter.correctionLevel = correctionLevel

        guard let outputImage = filter.outputImage else {
            return nil
        }
        let effectiveScale = max(scale, 1)
        let scaled = outputImage.transformed(by: CGAffineTransform(scaleX: effectiveScale, y: effectiveScale))
        return sharedContext.createCGImage(scaled, from: scaled.extent)
    }

    public static func generateNSImage(
        from payload: String,
        scale: CGFloat = 10,
        correctionLevel: String = "M"
    ) -> NSImage? {
        guard let cgImage = generateCGImage(from: payload, scale: scale, correctionLevel: correctionLevel) else {
            return nil
        }
        let size = NSSize(width: cgImage.width, height: cgImage.height)
        return NSImage(cgImage: cgImage, size: size)
    }
}
