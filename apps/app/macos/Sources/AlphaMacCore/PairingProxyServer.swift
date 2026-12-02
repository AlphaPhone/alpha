import Foundation
import Network

/// Errors thrown by `PairingProxyServer`.
public enum PairingProxyError: Error, LocalizedError {
    case invalidPort(UInt16)
    case listenerFailed(String)
    case alreadyStopped

    public var errorDescription: String? {
        switch self {
        case let .invalidPort(port):
            return "Invalid proxy port: \(port)"
        case let .listenerFailed(reason):
            return "Pairing proxy listener failed: \(reason)"
        case .alreadyStopped:
            return "Pairing proxy server is stopped."
        }
    }
}

/// Authenticated LAN/Tailscale HTTP + SSE reverse proxy built on `Network.framework` (`NWListener`).
///
/// Binds to `0.0.0.0:<proxyPort>` (default `18421`) and forwards authenticated requests to
/// loopback `127.0.0.1:<upstreamPort>`, streaming `text/event-stream` responses chunk-by-chunk.
/// - `GET /healthz` returns minimal `{"ok":true}` without secrets or auth.
/// - All other endpoints require `Authorization: Bearer <token>` verified in constant time (`401` otherwise).
public final class PairingProxyServer: @unchecked Sendable {
    public static let defaultPort: UInt16 = 18421

    private let requestedPort: UInt16
    private let upstreamPort: UInt16
    private let queue = DispatchQueue(label: "ai.alphacompute.alphamac.pairing-proxy", qos: .userInitiated)
    private let stateLock = NSLock()

    private var _bearerToken: String
    private var _upstreamBearerToken: String?
    private var listener: NWListener?
    private var activeHandlers: [ObjectIdentifier: ProxyConnectionHandler] = [:]
    private var _actualPort: UInt16 = 0
    private var _isRunning = false

    public var bearerToken: String {
        stateLock.withLock { _bearerToken }
    }

    public var upstreamBearerToken: String? {
        get { stateLock.withLock { _upstreamBearerToken } }
        set { stateLock.withLock { _upstreamBearerToken = newValue } }
    }

    public var actualPort: UInt16 {
        stateLock.withLock { _actualPort }
    }

    public var isRunning: Bool {
        stateLock.withLock { _isRunning }
    }

    public init(
        listenPort: UInt16 = PairingProxyServer.defaultPort,
        upstreamPort: UInt16,
        bearerToken: String = TokenGenerator.generateBearerToken(),
        upstreamBearerToken: String? = nil
    ) {
        self.requestedPort = listenPort
        self.upstreamPort = upstreamPort
        self._bearerToken = bearerToken
        self._upstreamBearerToken = upstreamBearerToken
    }

    deinit {
        stop()
    }

    /// Rotate the pairing bearer token to a fresh 256-bit random token.
    @discardableResult
    public func rotateToken() -> String {
        let next = TokenGenerator.generateBearerToken()
        stateLock.withLock {
            _bearerToken = next
        }
        return next
    }

    /// Update the active pairing bearer token explicitly.
    public func setToken(_ token: String) {
        stateLock.withLock {
            _bearerToken = token
        }
    }

    /// Build a live `PairingPayload` using auto-detected Tailscale/LAN address and current token.
    public func currentPairingPayload(
        hostName: String = Host.current().localizedName ?? ProcessInfo.processInfo.hostName
    ) -> (payload: PairingPayload, detected: DetectedHostAddress) {
        let detected = NetworkAddressDetector.detectBestHostAddress()
        let port = actualPort > 0 ? actualPort : (requestedPort > 0 ? requestedPort : Self.defaultPort)
        let endpoint = "http://\(detected.address):\(port)"
        let payload = PairingPayload(url: endpoint, token: bearerToken, name: hostName)
        return (payload, detected)
    }

    /// Start listening on `0.0.0.0:<listenPort>` (or an ephemeral port when `listenPort == 0`).
    /// Returns the actual bound TCP port.
    @discardableResult
    public func start() async throws -> UInt16 {
        if let existingPort = stateLock.withLock({ _isRunning ? _actualPort : nil }) {
            return existingPort
        }

        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
        if let tcpOptions = params.defaultProtocolStack.transportProtocol as? NWProtocolTCP.Options {
            tcpOptions.noDelay = true
        }

        let newListener: NWListener
        if requestedPort == 0 {
            newListener = try NWListener(using: params)
        } else {
            guard let nwPort = NWEndpoint.Port(rawValue: requestedPort) else {
                throw PairingProxyError.invalidPort(requestedPort)
            }
            newListener = try NWListener(using: params, on: nwPort)
        }

        newListener.newConnectionHandler = { [weak self] connection in
            self?.accept(connection)
        }

        return try await withCheckedThrowingContinuation { continuation in
            let resumeBox = OnceFlag()

            let finish: @Sendable (Result<UInt16, Error>) -> Void = { result in
                guard resumeBox.tryClaim() else { return }
                continuation.resume(with: result)
            }

            newListener.stateUpdateHandler = { [weak self] state in
                switch state {
                case .ready:
                    let boundPort = newListener.port?.rawValue ?? self?.requestedPort ?? 0
                    self?.stateLock.withLock {
                        self?.listener = newListener
                        self?._actualPort = boundPort
                        self?._isRunning = true
                    }
                    finish(.success(boundPort))
                case let .failed(error):
                    self?.stateLock.withLock {
                        self?._isRunning = false
                        self?._actualPort = 0
                        if self?.listener === newListener {
                            self?.listener = nil
                        }
                    }
                    finish(.failure(PairingProxyError.listenerFailed(error.localizedDescription)))
                case .cancelled:
                    self?.stateLock.withLock {
                        self?._isRunning = false
                        self?._actualPort = 0
                        if self?.listener === newListener {
                            self?.listener = nil
                        }
                    }
                    finish(.failure(PairingProxyError.alreadyStopped))
                default:
                    break
                }
            }

            stateLock.withLock {
                self.listener = newListener
            }
            newListener.start(queue: queue)
        }
    }

    /// Stop listening and close all active proxied connections cleanly.
    public func stop() {
        let (listenerToCancel, handlersToCancel) = stateLock.withLock { () -> (NWListener?, [ProxyConnectionHandler]) in
            let l = listener
            listener = nil
            _isRunning = false
            _actualPort = 0
            let handlers = Array(activeHandlers.values)
            activeHandlers.removeAll()
            return (l, handlers)
        }
        listenerToCancel?.stateUpdateHandler = nil
        listenerToCancel?.newConnectionHandler = nil
        listenerToCancel?.cancel()
        for handler in handlersToCancel {
            handler.cancel()
        }
    }

    private func accept(_ connection: NWConnection) {
        let connID = ObjectIdentifier(connection)
        let handler = ProxyConnectionHandler(
            connection: connection,
            queue: queue,
            upstreamPort: upstreamPort,
            tokenProvider: { [weak self] in self?.bearerToken ?? "" },
            upstreamTokenProvider: { [weak self] in self?.upstreamBearerToken },
            onClose: { [weak self] in
                guard let self else { return }
                _ = self.stateLock.withLock {
                    self.activeHandlers.removeValue(forKey: connID)
                }
            }
        )
        stateLock.withLock {
            activeHandlers[connID] = handler
        }
        handler.start()
    }
}

private final class OnceFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var claimed = false

    func tryClaim() -> Bool {
        lock.withLock {
            guard !claimed else { return false }
            claimed = true
            return true
        }
    }
}

// MARK: - HTTP/1.1 Connection & Streaming Reverse Proxy Handler

private struct ParsedHTTPRequest {
    let method: String
    let target: String
    let headers: [(name: String, value: String)]
    let body: Data

    func headerValue(named name: String) -> String? {
        let targetName = name.lowercased()
        return headers.first(where: { $0.name.lowercased() == targetName })?.value
    }
}

private final class ProxyConnectionHandler: @unchecked Sendable {
    private static let maxHeaderBytes = 64 * 1024
    private static let maxBodyBytes = 16 * 1024 * 1024
    private static let headerDelimiter = Data("\r\n\r\n".utf8)

    private let connection: NWConnection
    private let queue: DispatchQueue
    private let upstreamPort: UInt16
    private let tokenProvider: () -> String
    private let upstreamTokenProvider: () -> String?
    private let onClose: () -> Void

    private var readBuffer = Data()
    private var parsedHead: (method: String, target: String, headers: [(String, String)], contentLength: Int?, isChunked: Bool, bodyOffset: Int)?
    private var closed = false
    private var activeBridge: UpstreamStreamBridge?

    init(
        connection: NWConnection,
        queue: DispatchQueue,
        upstreamPort: UInt16,
        tokenProvider: @escaping () -> String,
        upstreamTokenProvider: @escaping () -> String?,
        onClose: @escaping () -> Void
    ) {
        self.connection = connection
        self.queue = queue
        self.upstreamPort = upstreamPort
        self.tokenProvider = tokenProvider
        self.upstreamTokenProvider = upstreamTokenProvider
        self.onClose = onClose
    }

    func start() {
        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .ready:
                self?.receiveMore()
            case .failed, .cancelled:
                self?.cleanup()
            default:
                break
            }
        }
        connection.start(queue: queue)
    }

    func cancel() {
        queue.async { [weak self] in
            self?.cleanup()
        }
    }

    private func receiveMore() {
        guard !closed else { return }
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, isComplete, error in
            guard let self, !self.closed else { return }
            if let data, !data.isEmpty {
                self.readBuffer.append(data)
            }
            if let error {
                _ = error
                self.cleanup()
                return
            }

            if self.tryProcessBuffer() {
                return
            }

            if isComplete {
                self.sendSimpleResponse(
                    status: 400,
                    reason: "Bad Request",
                    body: #"{"error":"incomplete_request"}"#
                )
                return
            }

            self.receiveMore()
        }
    }

    /// Returns `true` when the request has been handled (either dispatched or rejected with an error response).
    private func tryProcessBuffer() -> Bool {
        if parsedHead == nil {
            guard let range = readBuffer.range(of: Self.headerDelimiter) else {
                if readBuffer.count > Self.maxHeaderBytes {
                    sendSimpleResponse(status: 431, reason: "Request Header Fields Too Large", body: #"{"error":"headers_too_large"}"#)
                    return true
                }
                return false
            }

            let headData = readBuffer.subdata(in: 0..<range.lowerBound)
            guard let headString = String(data: headData, encoding: .utf8) else {
                sendSimpleResponse(status: 400, reason: "Bad Request", body: #"{"error":"invalid_header_encoding"}"#)
                return true
            }

            let lines = headString.components(separatedBy: "\r\n")
            guard let requestLine = lines.first else {
                sendSimpleResponse(status: 400, reason: "Bad Request", body: #"{"error":"empty_request_line"}"#)
                return true
            }
            let parts = requestLine.split(separator: " ", omittingEmptySubsequences: true)
            guard parts.count >= 2 else {
                sendSimpleResponse(status: 400, reason: "Bad Request", body: #"{"error":"malformed_request_line"}"#)
                return true
            }
            let method = String(parts[0]).uppercased()
            let target = String(parts[1])

            var headers: [(String, String)] = []
            var contentLength: Int?
            var isChunked = false
            for line in lines.dropFirst() where !line.isEmpty {
                guard let colon = line.firstIndex(of: ":") else { continue }
                let name = String(line[..<colon]).trimmingCharacters(in: .whitespaces)
                let value = String(line[line.index(after: colon)...]).trimmingCharacters(in: .whitespaces)
                headers.append((name, value))
                let lower = name.lowercased()
                if lower == "content-length", let parsedLen = Int(value), parsedLen >= 0 {
                    contentLength = parsedLen
                } else if lower == "transfer-encoding", value.lowercased().contains("chunked") {
                    isChunked = true
                }
            }

            if let contentLength, contentLength > Self.maxBodyBytes {
                sendSimpleResponse(status: 413, reason: "Payload Too Large", body: #"{"error":"payload_too_large"}"#)
                return true
            }

            parsedHead = (method, target, headers, contentLength, isChunked, range.upperBound)
        }

        guard let head = parsedHead else { return false }
        let bodyBytes = readBuffer.subdata(in: head.bodyOffset..<readBuffer.count)

        if head.isChunked {
            switch decodeChunkedBody(bodyBytes) {
            case .incomplete:
                if bodyBytes.count > Self.maxBodyBytes {
                    sendSimpleResponse(status: 413, reason: "Payload Too Large", body: #"{"error":"payload_too_large"}"#)
                    return true
                }
                return false
            case .malformed:
                sendSimpleResponse(status: 400, reason: "Bad Request", body: #"{"error":"malformed_chunked_body"}"#)
                return true
            case let .complete(decoded):
                let request = ParsedHTTPRequest(method: head.method, target: head.target, headers: head.headers, body: decoded)
                handleRequest(request)
                return true
            }
        }

        let expectedLen = head.contentLength ?? 0
        if bodyBytes.count < expectedLen {
            return false
        }

        let finalBody = expectedLen > 0 ? bodyBytes.prefix(expectedLen) : Data()
        let request = ParsedHTTPRequest(method: head.method, target: head.target, headers: head.headers, body: Data(finalBody))
        handleRequest(request)
        return true
    }

    private func handleRequest(_ request: ParsedHTTPRequest) {
        if request.method == "OPTIONS" {
            sendSimpleResponse(
                status: 204,
                reason: "No Content",
                body: "",
                extraHeaders: [
                    "Access-Control-Allow-Origin": "*",
                    "Access-Control-Allow-Methods": "GET, POST, PUT, PATCH, DELETE, OPTIONS",
                    "Access-Control-Allow-Headers": "Authorization, Content-Type, Accept",
                    "Access-Control-Max-Age": "600",
                ]
            )
            return
        }

        let pathOnly = request.target.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? request.target
        if request.method == "GET" && pathOnly == "/healthz" {
            sendSimpleResponse(
                status: 200,
                reason: "OK",
                body: #"{"ok":true}"#
            )
            return
        }

        // Verify 256-bit Bearer token using constant-time comparison.
        let expectedToken = tokenProvider()
        guard let authHeader = request.headerValue(named: "Authorization"),
              authHeader.hasPrefix("Bearer ") else {
            sendSimpleResponse(
                status: 401,
                reason: "Unauthorized",
                body: #"{"error":"unauthorized"}"#,
                extraHeaders: ["WWW-Authenticate": #"Bearer realm="AlphaMac""#]
            )
            return
        }
        let presentedToken = String(authHeader.dropFirst("Bearer ".count)).trimmingCharacters(in: .whitespaces)
        guard TokenGenerator.constantTimeEquals(presentedToken, expectedToken) else {
            sendSimpleResponse(
                status: 401,
                reason: "Unauthorized",
                body: #"{"error":"unauthorized"}"#,
                extraHeaders: ["WWW-Authenticate": #"Bearer realm="AlphaMac""#]
            )
            return
        }

        // Authorized: forward request to loopback agent daemon and stream response back.
        let normalizedTarget = request.target.hasPrefix("/") ? request.target : "/\(request.target)"
        guard let upstreamURL = URL(string: "http://127.0.0.1:\(upstreamPort)\(normalizedTarget)") else {
            sendSimpleResponse(status: 400, reason: "Bad Request", body: #"{"error":"invalid_target"}"#)
            return
        }

        var upstreamReq = URLRequest(url: upstreamURL)
        upstreamReq.httpMethod = request.method
        upstreamReq.timeoutInterval = 300
        if !request.body.isEmpty {
            upstreamReq.httpBody = request.body
        }

        let hopByHopHeaders: Set<String> = [
            "host", "connection", "keep-alive", "proxy-authenticate", "proxy-authorization",
            "te", "trailers", "transfer-encoding", "upgrade", "content-length", "authorization",
            "accept-encoding",
        ]
        for (name, value) in request.headers {
            if hopByHopHeaders.contains(name.lowercased()) {
                continue
            }
            upstreamReq.addValue(value, forHTTPHeaderField: name)
        }
        // Prevent transparent compression mismatches when streaming SSE/raw bodies.
        upstreamReq.setValue("identity", forHTTPHeaderField: "Accept-Encoding")

        if let internalToken = upstreamTokenProvider(), !internalToken.isEmpty {
            upstreamReq.setValue("Bearer \(internalToken)", forHTTPHeaderField: "Authorization")
        }

        let bridge = UpstreamStreamBridge(
            connection: connection,
            queue: queue,
            request: upstreamReq,
            onFinish: { [weak self] in
                self?.cleanup()
            }
        )
        self.activeBridge = bridge
        bridge.start()
    }

    private func sendSimpleResponse(
        status: Int,
        reason: String,
        body: String,
        extraHeaders: [String: String] = [:]
    ) {
        let bodyData = Data(body.utf8)
        var lines: [String] = [
            "HTTP/1.1 \(status) \(reason)",
            "Content-Type: application/json; charset=utf-8",
            "Content-Length: \(bodyData.count)",
            "Cache-Control: no-store",
            "Connection: close",
        ]
        for (k, v) in extraHeaders.sorted(by: { $0.key < $1.key }) {
            lines.append("\(k): \(v)")
        }
        var payload = Data((lines.joined(separator: "\r\n") + "\r\n\r\n").utf8)
        payload.append(bodyData)

        connection.send(content: payload, completion: .contentProcessed { [weak self] _ in
            self?.cleanup()
        })
    }

    private func cleanup() {
        guard !closed else { return }
        closed = true
        activeBridge?.cancel()
        activeBridge = nil
        connection.stateUpdateHandler = nil
        connection.cancel()
        onClose()
    }

    private enum ChunkedDecodeResult {
        case incomplete
        case malformed
        case complete(Data)
    }

    private func decodeChunkedBody(_ data: Data) -> ChunkedDecodeResult {
        var result = Data()
        var cursor = 0
        let crlf = Data("\r\n".utf8)

        while true {
            guard let lineEnd = data.range(of: crlf, in: cursor..<data.count) else {
                return .incomplete
            }
            let sizeLineData = data.subdata(in: cursor..<lineEnd.lowerBound)
            guard let sizeLine = String(data: sizeLineData, encoding: .utf8) else {
                return .malformed
            }
            let hexPart = sizeLine.split(separator: ";", maxSplits: 1).first.map(String.init)?.trimmingCharacters(in: .whitespaces) ?? ""
            guard let chunkSize = Int(hexPart, radix: 16), chunkSize >= 0 else {
                return .malformed
            }
            cursor = lineEnd.upperBound

            if chunkSize == 0 {
                // Expect trailing CRLF (or trailers ending in CRLFCRLF)
                if cursor + 2 <= data.count {
                    return .complete(result)
                }
                return .incomplete
            }

            if result.count + chunkSize > Self.maxBodyBytes {
                return .malformed
            }
            guard cursor + chunkSize + 2 <= data.count else {
                return .incomplete
            }
            result.append(data.subdata(in: cursor..<(cursor + chunkSize)))
            cursor += chunkSize + 2
        }
    }
}

/// Bridges a streaming `URLSessionDataTask` directly onto an `NWConnection` using HTTP/1.1 chunked
/// transfer encoding so both normal HTTP responses and `text/event-stream` SSE events flush immediately.
private final class UpstreamStreamBridge: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private let connection: NWConnection
    private let queue: DispatchQueue
    private let request: URLRequest
    private let onFinish: () -> Void

    private var session: URLSession?
    private var dataTask: URLSessionDataTask?
    private var sentHeaders = false
    private var finished = false

    init(
        connection: NWConnection,
        queue: DispatchQueue,
        request: URLRequest,
        onFinish: @escaping () -> Void
    ) {
        self.connection = connection
        self.queue = queue
        self.request = request
        self.onFinish = onFinish
        super.init()
    }

    func start() {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 300
        config.timeoutIntervalForResource = 0
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        let delegateQueue = OperationQueue()
        delegateQueue.maxConcurrentOperationCount = 1
        delegateQueue.underlyingQueue = queue

        let session = URLSession(configuration: config, delegate: self, delegateQueue: delegateQueue)
        self.session = session
        let task = session.dataTask(with: request)
        self.dataTask = task
        task.resume()
    }

    func cancel() {
        finished = true
        dataTask?.cancel()
        session?.invalidateAndCancel()
        dataTask = nil
        session = nil
    }

    func urlSession(
        _ session: URLSession,
        dataTask: URLSessionDataTask,
        didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        guard !finished else {
            completionHandler(.cancel)
            return
        }

        let httpResponse = response as? HTTPURLResponse
        let statusCode = httpResponse?.statusCode ?? 200
        let reason = HTTPURLResponse.localizedString(forStatusCode: statusCode)

        var headerLines: [String] = [
            "HTTP/1.1 \(statusCode) \(reason)",
        ]

        let strippedHeaders: Set<String> = [
            "transfer-encoding", "connection", "keep-alive", "content-length", "content-encoding",
        ]
        var contentType = ""
        if let fields = httpResponse?.allHeaderFields {
            for (rawKey, rawValue) in fields {
                let key = String(describing: rawKey)
                let value = String(describing: rawValue)
                let lower = key.lowercased()
                if strippedHeaders.contains(lower) {
                    continue
                }
                if lower == "content-type" {
                    contentType = value.lowercased()
                }
                headerLines.append("\(key): \(value)")
            }
        }

        if contentType.contains("text/event-stream") {
            headerLines.append("Cache-Control: no-cache")
            headerLines.append("X-Accel-Buffering: no")
        }
        headerLines.append("Transfer-Encoding: chunked")
        headerLines.append("Connection: close")

        sentHeaders = true
        let headData = Data((headerLines.joined(separator: "\r\n") + "\r\n\r\n").utf8)
        connection.send(content: headData, completion: .contentProcessed { _ in })
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard !finished, !data.isEmpty else { return }
        var frame = Data("\(String(data.count, radix: 16))\r\n".utf8)
        frame.append(data)
        frame.append(Data("\r\n".utf8))
        connection.send(content: frame, completion: .contentProcessed { _ in })
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard !finished else { return }
        finished = true

        if sentHeaders {
            let terminator = Data("0\r\n\r\n".utf8)
            connection.send(content: terminator, completion: .contentProcessed { [weak self] _ in
                self?.session?.finishTasksAndInvalidate()
                self?.session = nil
                self?.dataTask = nil
                self?.onFinish()
            })
        } else {
            let errBody = Data(#"{"error":"upstream_unreachable"}"#.utf8)
            let resp = [
                "HTTP/1.1 502 Bad Gateway",
                "Content-Type: application/json; charset=utf-8",
                "Content-Length: \(errBody.count)",
                "Cache-Control: no-store",
                "Connection: close",
            ].joined(separator: "\r\n") + "\r\n\r\n"
            var payload = Data(resp.utf8)
            payload.append(errBody)
            connection.send(content: payload, completion: .contentProcessed { [weak self] _ in
                self?.session?.finishTasksAndInvalidate()
                self?.session = nil
                self?.dataTask = nil
                self?.onFinish()
            })
        }
    }
}
