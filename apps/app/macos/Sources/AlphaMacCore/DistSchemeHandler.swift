import Foundation
import WebKit

/// Result of resolving a request URL against a static `dist/` directory.
public enum DistAssetResolution: Equatable, Sendable {
    case file(url: URL, mimeType: String)
    case forbidden
    case notFound
}

/// Pure, testable resolver for serving Vite `dist/` assets with strict path-traversal protection
/// and SPA `index.html` fallback.
public struct DistAssetResolver: Sendable {
    public let distRoot: URL
    private let canonicalRoot: URL

    public init(distRoot: URL) {
        self.distRoot = distRoot.standardizedFileURL
        self.canonicalRoot = distRoot.resolvingSymlinksInPath().standardizedFileURL
    }

    /// Resolve a URL against `distRoot`.
    /// - Rejects any explicit path traversal (`..`, percent-encoded `%2e%2e`, backslashes, null bytes)
    ///   or symlink escapes outside `distRoot` with `.forbidden`.
    /// - Serves existing regular files with accurate MIME types.
    /// - Falls back to `index.html` for extensionless SPA routes.
    /// - Returns `.notFound` for missing static assets that have a file extension.
    public func resolve(url: URL) -> DistAssetResolution {
        if Self.containsPathTraversal(url: url) {
            return .forbidden
        }

        var path = url.path
        if path.isEmpty || path == "/" {
            path = "/index.html"
        }

        let trimmed = path.hasPrefix("/") ? String(path.dropFirst()) : path
        let rawCandidate = distRoot.appendingPathComponent(trimmed).standardizedFileURL

        guard Self.isInside(candidate: rawCandidate, root: distRoot) else {
            return .forbidden
        }

        let fm = FileManager.default
        var isDirectory: ObjCBool = false
        if fm.fileExists(atPath: rawCandidate.path, isDirectory: &isDirectory) {
            let resolvedCandidate = rawCandidate.resolvingSymlinksInPath().standardizedFileURL
            guard Self.isInside(candidate: resolvedCandidate, root: canonicalRoot) else {
                return .forbidden
            }

            if !isDirectory.boolValue {
                let mime = Self.mimeType(forExtension: resolvedCandidate.pathExtension)
                return .file(url: resolvedCandidate, mimeType: mime)
            }

            let nestedIndex = resolvedCandidate.appendingPathComponent("index.html").resolvingSymlinksInPath().standardizedFileURL
            if Self.isInside(candidate: nestedIndex, root: canonicalRoot),
               fm.fileExists(atPath: nestedIndex.path) {
                return .file(url: nestedIndex, mimeType: Self.mimeType(forExtension: "html"))
            }
        }

        let ext = URL(fileURLWithPath: trimmed).pathExtension
        if ext.isEmpty {
            let indexURL = distRoot.appendingPathComponent("index.html").resolvingSymlinksInPath().standardizedFileURL
            if Self.isInside(candidate: indexURL, root: canonicalRoot),
               fm.fileExists(atPath: indexURL.path) {
                return .file(url: indexURL, mimeType: Self.mimeType(forExtension: "html"))
            }
        }

        return .notFound
    }

    /// Detect explicit traversal tokens in the raw URL string and decoded path layers.
    public static func containsPathTraversal(url: URL) -> Bool {
        let rawString = url.absoluteString
        let rawPath = extractRawPath(from: rawString)

        var forms: [String] = [rawPath, url.path]
        if let decodedOnce = rawPath.removingPercentEncoding {
            forms.append(decodedOnce)
            if let decodedTwice = decodedOnce.removingPercentEncoding {
                forms.append(decodedTwice)
            }
        }

        for form in forms {
            if form.contains("\0") || form.contains("\\") {
                return true
            }
            let segments = form.split(separator: "/", omittingEmptySubsequences: false)
            if segments.contains(where: { $0 == ".." }) {
                return true
            }
        }
        return false
    }

    /// Accurate MIME type mapping for Alpha web bundle assets.
    public static func mimeType(forExtension ext: String) -> String {
        switch ext.lowercased() {
        case "html", "htm": return "text/html; charset=utf-8"
        case "js", "mjs": return "application/javascript; charset=utf-8"
        case "css": return "text/css; charset=utf-8"
        case "json", "map": return "application/json; charset=utf-8"
        case "txt": return "text/plain; charset=utf-8"
        case "svg": return "image/svg+xml"
        case "png": return "image/png"
        case "jpg", "jpeg": return "image/jpeg"
        case "webp": return "image/webp"
        case "gif": return "image/gif"
        case "ico": return "image/x-icon"
        case "wasm": return "application/wasm"
        case "woff2": return "font/woff2"
        case "woff": return "font/woff"
        case "ttf": return "font/ttf"
        case "otf": return "font/otf"
        case "gz": return "application/gzip"
        case "mp3": return "audio/mpeg"
        case "wav": return "audio/wav"
        case "ogg": return "audio/ogg"
        case "mp4": return "video/mp4"
        case "webm": return "video/webm"
        case "pdf": return "application/pdf"
        default: return "application/octet-stream"
        }
    }

    private static func isInside(candidate: URL, root: URL) -> Bool {
        let rootPath = root.path.hasSuffix("/") && root.path.count > 1
            ? String(root.path.dropLast())
            : root.path
        return candidate.path == rootPath || candidate.path.hasPrefix(rootPath + "/")
    }

    private static func extractRawPath(from absoluteString: String) -> String {
        var working = absoluteString
        if let hashIdx = working.firstIndex(of: "#") {
            working = String(working[..<hashIdx])
        }
        if let queryIdx = working.firstIndex(of: "?") {
            working = String(working[..<queryIdx])
        }
        if let schemeRange = working.range(of: "://") {
            let afterScheme = working[schemeRange.upperBound...]
            if let slashIdx = afterScheme.firstIndex(of: "/") {
                return String(afterScheme[slashIdx...])
            }
            return "/"
        }
        return working
    }
}

/// Upstream loopback agent configuration used when `DistSchemeHandler` proxies `/agent/*`
/// requests from `alpha://localhost/agent/*` to the supervised local `apps/agent` daemon.
public struct LocalAgentUpstream: Sendable {
    public let baseURL: URL
    public let bearerToken: String?

    public init(baseURL: URL, bearerToken: String?) {
        self.baseURL = baseURL
        self.bearerToken = bearerToken
    }
}

/// `WKURLSchemeHandler` that serves `alpha/apps/app/dist/` locally on macOS (zero duplicated UI)
/// and transparently forwards same-origin `/agent/*` API + SSE calls to loopback `127.0.0.1:<port>`.
@MainActor
public final class DistSchemeHandler: NSObject, WKURLSchemeHandler {
    public static let scheme = "alpha"
    public static let entryURL = URL(string: "alpha://localhost/")!

    public let resolver: DistAssetResolver
    private let upstreamProvider: (@MainActor () -> LocalAgentUpstream?)?
    private var stoppedTasks = Set<ObjectIdentifier>()
    private var activeTasks: [ObjectIdentifier: Task<Void, Never>] = [:]

    public init(
        distRoot: URL,
        upstreamProvider: (@MainActor () -> LocalAgentUpstream?)? = nil
    ) {
        self.resolver = DistAssetResolver(distRoot: distRoot)
        self.upstreamProvider = upstreamProvider
        super.init()
    }

    /// Load the app with this scheme closed to its frames: a website shown in one must not reach `/agent/*`,
    /// where every request is given the owner's token.
    public static func loadEntry(in webView: WKWebView) {
        WKContentRuleListStore.default().compileContentRuleList(
            forIdentifier: "alpha-frames",
            encodedContentRuleList: #"[{"trigger":{"url-filter":"^\#(scheme):","load-context":["child-frame"]},"action":{"type":"block"}}]"#
        ) { rules, error in
            guard let rules else {
                webView.loadHTMLString("Alpha could not start: \(error?.localizedDescription ?? "unknown error")", baseURL: nil)
                return
            }
            webView.configuration.userContentController.add(rules)
            webView.load(URLRequest(url: entryURL))
        }
    }

    public func webView(_ webView: WKWebView, start urlSchemeTask: WKURLSchemeTask) {
        let key = ObjectIdentifier(urlSchemeTask)
        stoppedTasks.remove(key)

        guard let url = urlSchemeTask.request.url else {
            finishError(urlSchemeTask, key: key, error: URLError(.badURL))
            return
        }

        // Same-origin `/agent/*` requests from browserPlatform(location.origin) proxy cleanly
        // to the local supervised agent daemon without CSP or CORS issues.
        if url.path == "/agent" || url.path.hasPrefix("/agent/") {
            forwardAgentRequest(urlSchemeTask: urlSchemeTask, key: key, url: url)
            return
        }

        switch resolver.resolve(url: url) {
        case let .file(fileURL, mimeType):
            guard let data = try? Data(contentsOf: fileURL) else {
                respondText(urlSchemeTask, key: key, url: url, statusCode: 404, body: "Not Found")
                return
            }
            guard !stoppedTasks.contains(key) else { return }
            let response = HTTPURLResponse(
                url: url,
                statusCode: 200,
                httpVersion: "HTTP/1.1",
                headerFields: [
                    "Content-Type": mimeType,
                    "Content-Length": "\(data.count)",
                    "Cache-Control": "no-cache",
                    "X-Content-Type-Options": "nosniff",
                ]
            )!
            urlSchemeTask.didReceive(response)
            urlSchemeTask.didReceive(data)
            urlSchemeTask.didFinish()

        case .forbidden:
            respondText(urlSchemeTask, key: key, url: url, statusCode: 403, body: "Forbidden")

        case .notFound:
            respondText(urlSchemeTask, key: key, url: url, statusCode: 404, body: "Not Found")
        }
    }

    public func webView(_ webView: WKWebView, stop urlSchemeTask: WKURLSchemeTask) {
        let key = ObjectIdentifier(urlSchemeTask)
        stoppedTasks.insert(key)
        activeTasks.removeValue(forKey: key)?.cancel()
    }

    private func forwardAgentRequest(urlSchemeTask: WKURLSchemeTask, key: ObjectIdentifier, url: URL) {
        guard let upstream = upstreamProvider?() else {
            respondJSON(
                urlSchemeTask,
                key: key,
                url: url,
                statusCode: 503,
                body: #"{"error":"agent_daemon_unavailable"}"#
            )
            return
        }

        let strippedPath: String
        if url.path == "/agent" {
            strippedPath = "/"
        } else {
            strippedPath = String(url.path.dropFirst("/agent".count))
        }

        var components = URLComponents(url: upstream.baseURL, resolvingAgainstBaseURL: false)
        components?.path = strippedPath
        components?.percentEncodedQuery = url.query

        guard let targetURL = components?.url else {
            respondJSON(urlSchemeTask, key: key, url: url, statusCode: 400, body: #"{"error":"invalid_agent_path"}"#)
            return
        }

        var upstreamReq = URLRequest(url: targetURL)
        upstreamReq.httpMethod = urlSchemeTask.request.httpMethod ?? "GET"
        upstreamReq.httpBody = urlSchemeTask.request.httpBody
        upstreamReq.timeoutInterval = 300

        if let headers = urlSchemeTask.request.allHTTPHeaderFields {
            for (name, value) in headers {
                let lower = name.lowercased()
                if lower == "host" || lower == "authorization" || lower == "content-length" {
                    continue
                }
                upstreamReq.setValue(value, forHTTPHeaderField: name)
            }
        }
        if let token = upstream.bearerToken, !token.isEmpty {
            upstreamReq.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }

        let task = Task { [weak self] in
            var responded = false
            do {
                let (bytes, response) = try await URLSession.shared.bytes(for: upstreamReq)
                let httpResponse = response as? HTTPURLResponse
                let statusCode = httpResponse?.statusCode ?? 200
                var responseHeaders: [String: String] = [:]
                if let rawHeaders = httpResponse?.allHeaderFields {
                    for (k, v) in rawHeaders {
                        let headerName = String(describing: k)
                        let lower = headerName.lowercased()
                        if lower == "transfer-encoding" || lower == "content-encoding" || lower == "connection" {
                            continue
                        }
                        responseHeaders[headerName] = String(describing: v)
                    }
                }
                if responseHeaders["Content-Type"] == nil {
                    responseHeaders["Content-Type"] = "application/json; charset=utf-8"
                }

                let schemeResponse = HTTPURLResponse(
                    url: url,
                    statusCode: statusCode,
                    httpVersion: "HTTP/1.1",
                    headerFields: responseHeaders
                )!

                let shouldContinue = await MainActor.run { () -> Bool in
                    guard let self, !self.stoppedTasks.contains(key) else { return false }
                    urlSchemeTask.didReceive(schemeResponse)
                    return true
                }
                guard shouldContinue else { return }
                responded = true

                var buffer = Data()
                buffer.reserveCapacity(4096)
                let isSSE = (responseHeaders["Content-Type"] ?? "").lowercased().contains("text/event-stream")

                for try await byte in bytes {
                    if Task.isCancelled { break }
                    buffer.append(byte)
                    if (isSSE && byte == 0x0A) || buffer.count >= 4096 {
                        let chunk = buffer
                        buffer.removeAll(keepingCapacity: true)
                        let alive = await MainActor.run { () -> Bool in
                            guard let self, !self.stoppedTasks.contains(key) else { return false }
                            urlSchemeTask.didReceive(chunk)
                            return true
                        }
                        if !alive { return }
                    }
                }

                if !buffer.isEmpty {
                    let finalChunk = buffer
                    await MainActor.run {
                        guard let self, !self.stoppedTasks.contains(key) else { return }
                        urlSchemeTask.didReceive(finalChunk)
                    }
                }

                await MainActor.run {
                    guard let self else { return }
                    self.activeTasks.removeValue(forKey: key)
                    guard !self.stoppedTasks.contains(key) else {
                        self.stoppedTasks.remove(key)
                        return
                    }
                    urlSchemeTask.didFinish()
                }
            } catch {
                await MainActor.run { [responded] in
                    guard let self else { return }
                    self.activeTasks.removeValue(forKey: key)
                    guard !self.stoppedTasks.contains(key) else {
                        self.stoppedTasks.remove(key)
                        return
                    }
                    guard !responded else {
                        urlSchemeTask.didFailWithError(error)
                        return
                    }
                    self.respondJSON(
                        urlSchemeTask,
                        key: key,
                        url: url,
                        statusCode: 502,
                        body: #"{"error":"agent_upstream_unreachable"}"#
                    )
                }
            }
        }

        activeTasks[key] = task
    }

    private func respondText(
        _ urlSchemeTask: WKURLSchemeTask,
        key: ObjectIdentifier,
        url: URL,
        statusCode: Int,
        body: String
    ) {
        guard !stoppedTasks.contains(key) else { return }
        let data = Data(body.utf8)
        let response = HTTPURLResponse(
            url: url,
            statusCode: statusCode,
            httpVersion: "HTTP/1.1",
            headerFields: [
                "Content-Type": "text/plain; charset=utf-8",
                "Content-Length": "\(data.count)",
                "Cache-Control": "no-store",
            ]
        )!
        urlSchemeTask.didReceive(response)
        urlSchemeTask.didReceive(data)
        urlSchemeTask.didFinish()
    }

    private func respondJSON(
        _ urlSchemeTask: WKURLSchemeTask,
        key: ObjectIdentifier,
        url: URL,
        statusCode: Int,
        body: String
    ) {
        guard !stoppedTasks.contains(key) else { return }
        let data = Data(body.utf8)
        let response = HTTPURLResponse(
            url: url,
            statusCode: statusCode,
            httpVersion: "HTTP/1.1",
            headerFields: [
                "Content-Type": "application/json; charset=utf-8",
                "Content-Length": "\(data.count)",
                "Cache-Control": "no-store",
            ]
        )!
        urlSchemeTask.didReceive(response)
        urlSchemeTask.didReceive(data)
        urlSchemeTask.didFinish()
    }

    private func finishError(_ urlSchemeTask: WKURLSchemeTask, key: ObjectIdentifier, error: Error) {
        guard !stoppedTasks.contains(key) else { return }
        urlSchemeTask.didFailWithError(error)
    }
}
