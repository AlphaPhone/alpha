import Foundation
import Network
import XCTest
@testable import AlphaMacCore

final class PairingProxyServerTests: XCTestCase {

    func testPairingProxyAuthForwardingAndSSEStreamingE2E() async throws {
        // 1. Start a real mock loopback backend supporting GET, POST JSON, and timed SSE streaming.
        let mockBackend = MockLoopbackBackend(expectedUpstreamToken: "internal-daemon-secret")
        let backendPort = try await mockBackend.start()
        defer { mockBackend.stop() }

        // 2. Start PairingProxyServer on an ephemeral port pointing at the mock backend.
        let token = TokenGenerator.generateBearerToken()
        let proxy = PairingProxyServer(
            listenPort: 0,
            upstreamPort: backendPort,
            bearerToken: token,
            upstreamBearerToken: "internal-daemon-secret"
        )
        let proxyPort = try await proxy.start()
        defer { proxy.stop() }

        XCTAssertGreaterThan(proxyPort, 0)
        XCTAssertTrue(proxy.isRunning)

        let session = URLSession(configuration: .ephemeral)
        defer { session.invalidateAndCancel() }

        // 3. /healthz works without auth and returns minimal {"ok":true} without secrets.
        do {
            let url = URL(string: "http://127.0.0.1:\(proxyPort)/healthz")!
            let (data, response) = try await session.data(from: url)
            let http = try XCTUnwrap(response as? HTTPURLResponse)
            XCTAssertEqual(http.statusCode, 200)
            let bodyStr = try XCTUnwrap(String(data: data, encoding: .utf8))
            XCTAssertFalse(bodyStr.contains(token))
            XCTAssertFalse(bodyStr.contains("internal-daemon-secret"))
            let json = try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? [String: Any])
            XCTAssertEqual(json["ok"] as? Bool, true)
            XCTAssertEqual(json.count, 1)
        }

        // 4. Missing Authorization token -> 401.
        do {
            let url = URL(string: "http://127.0.0.1:\(proxyPort)/api/health")!
            let (_, response) = try await session.data(from: url)
            let http = try XCTUnwrap(response as? HTTPURLResponse)
            XCTAssertEqual(http.statusCode, 401)
        }

        // 5. Wrong Authorization token -> 401.
        do {
            var req = URLRequest(url: URL(string: "http://127.0.0.1:\(proxyPort)/api/health")!)
            req.setValue("Bearer wrong-token-value-12345", forHTTPHeaderField: "Authorization")
            let (_, response) = try await session.data(for: req)
            let http = try XCTUnwrap(response as? HTTPURLResponse)
            XCTAssertEqual(http.statusCode, 401)
        }

        // 6. Valid token proxies GET request cleanly and swaps to upstream internal token.
        do {
            var req = URLRequest(url: URL(string: "http://127.0.0.1:\(proxyPort)/api/health")!)
            req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            let (data, response) = try await session.data(for: req)
            let http = try XCTUnwrap(response as? HTTPURLResponse)
            XCTAssertEqual(http.statusCode, 200)
            let json = try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? [String: Any])
            XCTAssertEqual(json["ready"] as? Bool, true)
            XCTAssertEqual(json["upstreamAuthValid"] as? Bool, true)
        }

        // 7. Valid token proxies POST JSON body cleanly.
        do {
            var req = URLRequest(url: URL(string: "http://127.0.0.1:\(proxyPort)/api/echo")!)
            req.httpMethod = "POST"
            req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            let payload: [String: Any] = ["prompt": "Hello Alpha", "count": 42]
            req.httpBody = try JSONSerialization.data(withJSONObject: payload)

            let (data, response) = try await session.data(for: req)
            let http = try XCTUnwrap(response as? HTTPURLResponse)
            XCTAssertEqual(http.statusCode, 200)
            let json = try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? [String: Any])
            XCTAssertEqual(json["method"] as? String, "POST")
            let echoed = try XCTUnwrap(json["echo"] as? [String: Any])
            XCTAssertEqual(echoed["prompt"] as? String, "Hello Alpha")
            XCTAssertEqual(echoed["count"] as? Int, 42)
        }

        // 8. Valid token proxies SSE streaming response (`text/event-stream`) incrementally.
        do {
            var req = URLRequest(url: URL(string: "http://127.0.0.1:\(proxyPort)/api/stream")!)
            req.httpMethod = "POST"
            req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.setValue("text/event-stream", forHTTPHeaderField: "Accept")
            req.httpBody = Data(#"{"text":"stream test"}"#.utf8)

            let (bytes, response) = try await session.bytes(for: req)
            let http = try XCTUnwrap(response as? HTTPURLResponse)
            XCTAssertEqual(http.statusCode, 200)
            let contentType = http.value(forHTTPHeaderField: "Content-Type") ?? ""
            XCTAssertTrue(contentType.lowercased().contains("text/event-stream"), "Expected SSE content type, got: \(contentType)")

            var events: [String] = []
            for try await line in bytes.lines {
                if line.hasPrefix("data: ") {
                    events.append(String(line.dropFirst("data: ".count)))
                }
            }
            XCTAssertEqual(events, [
                #"{"delta":"Hello "}"#,
                #"{"delta":"from "}"#,
                #"{"delta":"AlphaMac"}"#,
            ])
        }

        // 9. Rotating token invalidates old token and authorizes new token immediately.
        let rotated = proxy.rotateToken()
        XCTAssertNotEqual(rotated, token)

        do {
            var oldReq = URLRequest(url: URL(string: "http://127.0.0.1:\(proxyPort)/api/health")!)
            oldReq.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            let (_, oldResp) = try await session.data(for: oldReq)
            XCTAssertEqual((oldResp as? HTTPURLResponse)?.statusCode, 401)

            var newReq = URLRequest(url: URL(string: "http://127.0.0.1:\(proxyPort)/api/health")!)
            newReq.setValue("Bearer \(rotated)", forHTTPHeaderField: "Authorization")
            let (_, newResp) = try await session.data(for: newReq)
            XCTAssertEqual((newResp as? HTTPURLResponse)?.statusCode, 200)
        }
    }
}

// MARK: - Minimal Loopback HTTP + SSE Mock Backend

private final class TestOnceFlag: @unchecked Sendable {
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

final class MockLoopbackBackend: @unchecked Sendable {
    private let expectedUpstreamToken: String
    private let queue = DispatchQueue(label: "ai.alphacompute.alphamac.tests.mock-backend")
    private var listener: NWListener?
    private var received: [String] = []

    var requestedPaths: [String] { queue.sync { received } }

    init(expectedUpstreamToken: String) {
        self.expectedUpstreamToken = expectedUpstreamToken
    }

    func start() async throws -> UInt16 {
        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
        let newListener = try NWListener(using: params)
        newListener.newConnectionHandler = { [weak self] conn in
            self?.handle(connection: conn)
        }

        return try await withCheckedThrowingContinuation { continuation in
            let once = TestOnceFlag()
            newListener.stateUpdateHandler = { [weak self] state in
                switch state {
                case .ready:
                    let port = newListener.port?.rawValue ?? 0
                    self?.listener = newListener
                    if once.tryClaim() { continuation.resume(returning: port) }
                case let .failed(error):
                    if once.tryClaim() { continuation.resume(throwing: error) }
                default:
                    break
                }
            }
            newListener.start(queue: queue)
        }
    }

    func stop() {
        listener?.cancel()
        listener = nil
    }

    private func handle(connection: NWConnection) {
        var buffer = Data()
        let delimiter = Data("\r\n\r\n".utf8)

        func readLoop() {
            connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, isComplete, error in
                guard let self else { return }
                if let data { buffer.append(data) }
                if error != nil {
                    connection.cancel()
                    return
                }

                if let range = buffer.range(of: delimiter) {
                    let headData = buffer.subdata(in: 0..<range.lowerBound)
                    let headText = String(data: headData, encoding: .utf8) ?? ""
                    let lines = headText.components(separatedBy: "\r\n")
                    let parts = (lines.first ?? "").split(separator: " ")
                    let method = parts.count > 0 ? String(parts[0]) : "GET"
                    let path = parts.count > 1 ? String(parts[1]) : "/"

                    var headers: [String: String] = [:]
                    for line in lines.dropFirst() {
                        if let idx = line.firstIndex(of: ":") {
                            let k = line[..<idx].trimmingCharacters(in: .whitespaces).lowercased()
                            let v = line[line.index(after: idx)...].trimmingCharacters(in: .whitespaces)
                            headers[k] = v
                        }
                    }

                    let contentLength = Int(headers["content-length"] ?? "0") ?? 0
                    let bodyBytes = buffer.subdata(in: range.upperBound..<buffer.count)
                    if bodyBytes.count >= contentLength {
                        let body = Data(bodyBytes.prefix(contentLength))
                        self.respond(connection: connection, method: method, path: path, headers: headers, body: body)
                        return
                    }
                }

                if isComplete {
                    connection.cancel()
                } else {
                    readLoop()
                }
            }
        }

        connection.stateUpdateHandler = { state in
            if case .ready = state {
                readLoop()
            }
        }
        connection.start(queue: queue)
    }

    private func respond(
        connection: NWConnection,
        method: String,
        path: String,
        headers: [String: String],
        body: Data
    ) {
        let authHeader = headers["authorization"] ?? ""
        let upstreamAuthValid = authHeader == "Bearer \(expectedUpstreamToken)"
        received.append(path)

        if path == "/api/cut-stream" {
            let cut = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: 1000\r\n\r\ndata: first\n\n"
            connection.send(content: Data(cut.utf8), completion: .contentProcessed { [queue] _ in
                queue.asyncAfter(deadline: .now() + 0.5) { connection.cancel() }
            })
            return
        }

        if method == "GET" && path == "/api/health" {
            let json = #"{"ready":true,"upstreamAuthValid":\#(upstreamAuthValid ? "true" : "false")}"#
            sendHTTP(connection: connection, status: "200 OK", contentType: "application/json", body: Data(json.utf8))
            return
        }

        if method == "POST" && path == "/api/echo" {
            let parsedBody = (try? JSONSerialization.jsonObject(with: body)) ?? [:]
            let responseObj: [String: Any] = [
                "method": method,
                "upstreamAuthValid": upstreamAuthValid,
                "echo": parsedBody,
            ]
            let encoded = (try? JSONSerialization.data(withJSONObject: responseObj)) ?? Data("{}".utf8)
            sendHTTP(connection: connection, status: "200 OK", contentType: "application/json", body: encoded)
            return
        }

        if method == "POST" && path == "/api/stream" {
            let head = [
                "HTTP/1.1 200 OK",
                "Content-Type: text/event-stream; charset=utf-8",
                "Cache-Control: no-cache",
                "Connection: close",
            ].joined(separator: "\r\n") + "\r\n\r\n"

            let events = [
                "data: {\"delta\":\"Hello \"}\n\n",
                "data: {\"delta\":\"from \"}\n\n",
                "data: {\"delta\":\"AlphaMac\"}\n\n",
            ]

            connection.send(content: Data(head.utf8), completion: .contentProcessed { [weak self] _ in
                guard let self else { return }
                func sendNext(_ index: Int) {
                    if index >= events.count {
                        connection.send(content: nil, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in
                            connection.cancel()
                        })
                        return
                    }
                    self.queue.asyncAfter(deadline: .now() + 0.03) {
                        connection.send(content: Data(events[index].utf8), completion: .contentProcessed { _ in
                            sendNext(index + 1)
                        })
                    }
                }
                sendNext(0)
            })
            return
        }

        sendHTTP(connection: connection, status: "404 Not Found", contentType: "application/json", body: Data(#"{"error":"not_found"}"#.utf8))
    }

    private func sendHTTP(connection: NWConnection, status: String, contentType: String, body: Data) {
        let head = [
            "HTTP/1.1 \(status)",
            "Content-Type: \(contentType)",
            "Content-Length: \(body.count)",
            "Connection: close",
        ].joined(separator: "\r\n") + "\r\n\r\n"
        var payload = Data(head.utf8)
        payload.append(body)
        connection.send(content: payload, completion: .contentProcessed { _ in
            connection.cancel()
        })
    }
}
