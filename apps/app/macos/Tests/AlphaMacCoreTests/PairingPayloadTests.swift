import XCTest
@testable import AlphaMacCore

final class PairingPayloadTests: XCTestCase {

    func testPairingPayloadURLRoundTrip() throws {
        let token = TokenGenerator.generateBearerToken()
        let original = PairingPayload(
            url: "http://100.88.12.34:18421/",
            token: token,
            name: "MacBook Pro (Studio & Desk)"
        )

        let encodedURL = try XCTUnwrap(original.toURL())
        XCTAssertEqual(encodedURL.scheme, "alpha-pair")
        XCTAssertEqual(encodedURL.host, "v1")

        let decoded = try PairingPayload.parse(url: encodedURL)
        XCTAssertEqual(decoded.version, 1)
        XCTAssertEqual(decoded.url, "http://100.88.12.34:18421")
        XCTAssertEqual(decoded.token, token)
        XCTAssertEqual(decoded.name, "MacBook Pro (Studio & Desk)")
        XCTAssertEqual(decoded, original)

        let decodedFromString = try PairingPayload.parse(urlString: encodedURL.absoluteString)
        XCTAssertEqual(decodedFromString, original)
    }

    func testPairingPayloadRejectsInvalidURLs() {
        XCTAssertThrowsError(try PairingPayload.parse(urlString: "https://example.com/?url=http://1.2.3.4:18421&token=abc&name=Mac")) { err in
            XCTAssertEqual(err as? PairingPayloadError, .unsupportedScheme("https"))
        }
        XCTAssertThrowsError(try PairingPayload.parse(urlString: "alpha-pair://v2?url=http://1.2.3.4:18421&token=abc&name=Mac")) { err in
            XCTAssertEqual(err as? PairingPayloadError, .unsupportedVersion("v2"))
        }
        XCTAssertThrowsError(try PairingPayload.parse(urlString: "alpha-pair://v1?url=http://1.2.3.4:18421&name=Mac")) { err in
            XCTAssertEqual(err as? PairingPayloadError, .missingField("token"))
        }
        XCTAssertThrowsError(try PairingPayload.parse(urlString: "alpha-pair://v1?url=ftp://1.2.3.4:18421&token=abc&name=Mac")) { err in
            XCTAssertEqual(err as? PairingPayloadError, .invalidEndpointURL("ftp://1.2.3.4:18421"))
        }
    }

    func testCoreImageQRCodeGeneration() throws {
        let payload = PairingPayload(
            url: "http://100.101.102.103:18421",
            token: TokenGenerator.generateBearerToken(),
            name: "Alpha Mac"
        )
        let urlString = try XCTUnwrap(payload.toURLString())

        let cgImage = QRCodeGenerator.generateCGImage(from: urlString, scale: 8)
        XCTAssertNotNil(cgImage)
        XCTAssertGreaterThan(cgImage?.width ?? 0, 100)
        XCTAssertGreaterThan(cgImage?.height ?? 0, 100)
        XCTAssertEqual(cgImage?.width, cgImage?.height)

        let nsImage = QRCodeGenerator.generateNSImage(from: urlString, scale: 8)
        XCTAssertNotNil(nsImage)
        XCTAssertGreaterThan(nsImage?.size.width ?? 0, 100)
        XCTAssertGreaterThan(nsImage?.size.height ?? 0, 100)

        XCTAssertNil(QRCodeGenerator.generateCGImage(from: ""))
    }

    func testTailscaleCGNATBoundaryDetection() {
        XCTAssertFalse(NetworkAddressDetector.isTailscaleCGNAT("100.63.255.255"))
        XCTAssertTrue(NetworkAddressDetector.isTailscaleCGNAT("100.64.0.0"))
        XCTAssertTrue(NetworkAddressDetector.isTailscaleCGNAT("100.100.55.12"))
        XCTAssertTrue(NetworkAddressDetector.isTailscaleCGNAT("100.127.255.255"))
        XCTAssertFalse(NetworkAddressDetector.isTailscaleCGNAT("100.128.0.0"))
        XCTAssertFalse(NetworkAddressDetector.isTailscaleCGNAT("192.168.1.42"))
    }

    func testNetworkAddressSelectionPrefersTailscaleThenEn0LAN() {
        let withTailscale = NetworkAddressDetector.selectBestAddress(from: [
            NetworkInterfaceAddress(interfaceName: "lo0", address: "127.0.0.1", isLoopback: true),
            NetworkInterfaceAddress(interfaceName: "en0", address: "192.168.1.25"),
            NetworkInterfaceAddress(interfaceName: "utun4", address: "100.92.14.8"),
        ])
        XCTAssertEqual(withTailscale.address, "100.92.14.8")
        XCTAssertEqual(withTailscale.kind, .tailscale)
        XCTAssertEqual(withTailscale.interfaceName, "utun4")

        let lanOnly = NetworkAddressDetector.selectBestAddress(from: [
            NetworkInterfaceAddress(interfaceName: "lo0", address: "127.0.0.1", isLoopback: true),
            NetworkInterfaceAddress(interfaceName: "en5", address: "169.254.12.9"),
            NetworkInterfaceAddress(interfaceName: "en1", address: "10.0.0.15"),
            NetworkInterfaceAddress(interfaceName: "en0", address: "192.168.1.25"),
        ])
        XCTAssertEqual(lanOnly.address, "192.168.1.25")
        XCTAssertEqual(lanOnly.kind, .lan)
        XCTAssertEqual(lanOnly.interfaceName, "en0")

        let secondaryEn = NetworkAddressDetector.selectBestAddress(from: [
            NetworkInterfaceAddress(interfaceName: "lo0", address: "127.0.0.1", isLoopback: true),
            NetworkInterfaceAddress(interfaceName: "en2", address: "10.0.1.9"),
        ])
        XCTAssertEqual(secondaryEn.address, "10.0.1.9")
        XCTAssertEqual(secondaryEn.kind, .lan)
        XCTAssertEqual(secondaryEn.interfaceName, "en2")

        let loopbackFallback = NetworkAddressDetector.selectBestAddress(from: [
            NetworkInterfaceAddress(interfaceName: "lo0", address: "127.0.0.1", isLoopback: true),
        ])
        XCTAssertEqual(loopbackFallback.address, "127.0.0.1")
        XCTAssertEqual(loopbackFallback.kind, .loopback)
    }

    func testTokenGeneratorEntropyAndConstantTimeComparison() {
        let t1 = TokenGenerator.generateBearerToken()
        let t2 = TokenGenerator.generateBearerToken()
        XCTAssertGreaterThanOrEqual(t1.count, 43) // 32 bytes base64url = 43 chars
        XCTAssertNotEqual(t1, t2)
        XCTAssertTrue(TokenGenerator.constantTimeEquals(t1, t1))
        XCTAssertFalse(TokenGenerator.constantTimeEquals(t1, t2))
        XCTAssertFalse(TokenGenerator.constantTimeEquals(t1, t1 + "x"))
        XCTAssertFalse(TokenGenerator.constantTimeEquals("", ""))
    }
}
