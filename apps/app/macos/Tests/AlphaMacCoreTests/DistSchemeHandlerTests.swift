import Foundation
import WebKit
import XCTest
@testable import AlphaMacCore

final class DistSchemeHandlerTests: XCTestCase {
    private var tempRoot: URL!
    private var distDir: URL!
    private var secretFile: URL!

    override func setUpWithError() throws {
        try super.setUpWithError()
        let fm = FileManager.default
        tempRoot = fm.temporaryDirectory.appendingPathComponent("AlphaMacDistTests-\(UUID().uuidString)", isDirectory: true)
        distDir = tempRoot.appendingPathComponent("dist", isDirectory: true)
        try fm.createDirectory(at: distDir.appendingPathComponent("assets", isDirectory: true), withIntermediateDirectories: true)
        try fm.createDirectory(at: distDir.appendingPathComponent("fonts", isDirectory: true), withIntermediateDirectories: true)
        try fm.createDirectory(at: distDir.appendingPathComponent("icons", isDirectory: true), withIntermediateDirectories: true)
        try fm.createDirectory(at: distDir.appendingPathComponent("ocr", isDirectory: true), withIntermediateDirectories: true)

        try "<!doctype html><html><body>Alpha</body></html>".write(
            to: distDir.appendingPathComponent("index.html"),
            atomically: true,
            encoding: .utf8
        )
        try "console.log('alpha');".write(
            to: distDir.appendingPathComponent("assets/index.js"),
            atomically: true,
            encoding: .utf8
        )
        try "body { color: black; }".write(
            to: distDir.appendingPathComponent("assets/style.css"),
            atomically: true,
            encoding: .utf8
        )
        try "<svg></svg>".write(
            to: distDir.appendingPathComponent("icons/mark.svg"),
            atomically: true,
            encoding: .utf8
        )
        try Data([0x89, 0x50, 0x4E, 0x47]).write(to: distDir.appendingPathComponent("icons/icon.png"))
        try Data([0x77, 0x4F, 0x46, 0x32]).write(to: distDir.appendingPathComponent("fonts/inter.woff2"))
        try #"{"name":"Alpha"}"#.write(
            to: distDir.appendingPathComponent("manifest.json"),
            atomically: true,
            encoding: .utf8
        )
        try Data([0x00, 0x61, 0x73, 0x6D]).write(to: distDir.appendingPathComponent("ocr/core.wasm"))

        secretFile = tempRoot.appendingPathComponent("secret.txt")
        try "TOP_SECRET".write(to: secretFile, atomically: true, encoding: .utf8)

        // Symlink inside dist pointing outside distRoot.
        let escapeLink = distDir.appendingPathComponent("escape.txt")
        try fm.createSymbolicLink(at: escapeLink, withDestinationURL: secretFile)
    }

    override func tearDownWithError() throws {
        if let tempRoot {
            try? FileManager.default.removeItem(at: tempRoot)
        }
        try super.tearDownWithError()
    }

    func testMIMETypesAndDirectAssetResolution() throws {
        let resolver = DistAssetResolver(distRoot: distDir)

        let expectations: [(String, String)] = [
            ("alpha://localhost/", "text/html; charset=utf-8"),
            ("alpha://localhost/index.html", "text/html; charset=utf-8"),
            ("alpha://localhost/assets/index.js", "application/javascript; charset=utf-8"),
            ("alpha://localhost/assets/style.css", "text/css; charset=utf-8"),
            ("alpha://localhost/icons/mark.svg", "image/svg+xml"),
            ("alpha://localhost/icons/icon.png", "image/png"),
            ("alpha://localhost/fonts/inter.woff2", "font/woff2"),
            ("alpha://localhost/manifest.json", "application/json; charset=utf-8"),
            ("alpha://localhost/ocr/core.wasm", "application/wasm"),
        ]

        for (urlStr, expectedMIME) in expectations {
            let url = try XCTUnwrap(URL(string: urlStr))
            let result = resolver.resolve(url: url)
            switch result {
            case let .file(_, mime):
                XCTAssertEqual(mime, expectedMIME, "MIME mismatch for \(urlStr)")
            default:
                XCTFail("Expected .file for \(urlStr), got \(result)")
            }
        }
    }

    func testSPAFallbackAndMissingStaticAsset404() throws {
        let resolver = DistAssetResolver(distRoot: distDir)
        let canonicalIndex = distDir.appendingPathComponent("index.html").resolvingSymlinksInPath().standardizedFileURL

        for spaRoute in ["alpha://localhost/notes", "alpha://localhost/settings/ai/models", "alpha://localhost/chat/12345"] {
            let url = try XCTUnwrap(URL(string: spaRoute))
            XCTAssertEqual(
                resolver.resolve(url: url),
                .file(url: canonicalIndex, mimeType: "text/html; charset=utf-8"),
                "Expected SPA index.html fallback for \(spaRoute)"
            )
        }

        let missingAsset = try XCTUnwrap(URL(string: "alpha://localhost/assets/does-not-exist.js"))
        XCTAssertEqual(resolver.resolve(url: missingAsset), .notFound)
    }

    @MainActor
    func testPageReachesTheAgentAndItsFramesDoNot() async throws {
        let backend = MockLoopbackBackend(expectedUpstreamToken: "internal-daemon-secret")
        let port = try await backend.start()
        defer { backend.stop() }

        try #"""
        <!doctype html><script>
        addEventListener("message", async () => {
          let text = "";
          try {
            const reader = (await fetch("/agent/api/cut-stream", { method: "POST" })).body.getReader();
            for (let part = await reader.read(); !part.done; part = await reader.read()) text += new TextDecoder().decode(part.value);
            document.title = text.trim() + " ended";
          } catch { document.title = text.trim() + " failed"; }
        });
        </script>
        <iframe sandbox="allow-scripts" srcdoc="<script>
          fetch('alpha://localhost/agent/api/echo', { mode: 'no-cors', method: 'POST', body: '{}' }).catch(() => {}).finally(() => parent.postMessage('sent', '*'));
        </script>"></iframe>
        """#.write(to: distDir.appendingPathComponent("index.html"), atomically: true, encoding: .utf8)

        let handler = DistSchemeHandler(distRoot: distDir) {
            LocalAgentUpstream(baseURL: URL(string: "http://127.0.0.1:\(port)")!, bearerToken: "internal-daemon-secret")
        }
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.setURLSchemeHandler(handler, forURLScheme: DistSchemeHandler.scheme)
        let webView = WKWebView(frame: .zero, configuration: configuration)
        DistSchemeHandler.loadEntry(in: webView)

        let deadline = Date().addingTimeInterval(60)
        while (webView.title ?? "").isEmpty && Date() < deadline {
            try await Task.sleep(nanoseconds: 50_000_000)
        }
        XCTAssertEqual(webView.title, "data: first failed")
        XCTAssertEqual(backend.requestedPaths, ["/api/cut-stream"])
    }

    func testPathTraversalAndSymlinkEscapeBlocked() throws {
        let resolver = DistAssetResolver(distRoot: distDir)

        let traversalURLs = [
            "alpha://localhost/../secret.txt",
            "alpha://localhost/assets/../../secret.txt",
            "alpha://localhost/%2e%2e/secret.txt",
            "alpha://localhost/%252e%252e/secret.txt",
            "alpha://localhost/assets/..%2f..%2fsecret.txt",
            "alpha://localhost/escape.txt",
        ]

        for raw in traversalURLs {
            let url = try XCTUnwrap(URL(string: raw))
            XCTAssertEqual(
                resolver.resolve(url: url),
                .forbidden,
                "Traversal/escape URL must be rejected with .forbidden: \(raw)"
            )
        }
    }
}
