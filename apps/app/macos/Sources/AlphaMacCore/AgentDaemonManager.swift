import Combine
import Foundation

/// Lifecycle state of the local supervised `alpha/apps/agent` daemon.
public enum AgentDaemonState: Equatable, Sendable {
    case stopped
    case starting
    case running
    case failed(String)

    public var label: String {
        switch self {
        case .stopped: return "Stopped"
        case .starting: return "Starting…"
        case .running: return "Running"
        case .failed: return "Error"
        }
    }

    public var isHealthy: Bool {
        if case .running = self { return true }
        return false
    }
}

/// One diagnostic log line captured from the agent daemon's stdout or stderr.
public struct DaemonLogEntry: Identifiable, Equatable, Sendable {
    public enum StreamKind: String, Sendable {
        case stdout
        case stderr
        case system
    }

    public let id: UUID
    public let timestamp: Date
    public let stream: StreamKind
    public let message: String

    public init(id: UUID = UUID(), timestamp: Date = Date(), stream: StreamKind, message: String) {
        self.id = id
        self.timestamp = timestamp
        self.stream = stream
        self.message = message
    }
}

/// Configuration for launching the local macOS Alpha agent daemon.
public struct AgentDaemonConfiguration: Sendable {
    public let port: UInt16
    public let agentDirectory: URL?
    public let policyPath: URL?
    public let stateDirectory: URL
    public let nodeExecutable: URL?
    public let maxLogEntries: Int

    public init(
        port: UInt16 = 18420,
        agentDirectory: URL? = nil,
        policyPath: URL? = nil,
        stateDirectory: URL = AgentDaemonConfiguration.defaultStateDirectory(),
        nodeExecutable: URL? = nil,
        maxLogEntries: Int = 500
    ) {
        self.port = port
        self.agentDirectory = agentDirectory
        self.policyPath = policyPath
        self.stateDirectory = stateDirectory
        self.nodeExecutable = nodeExecutable
        self.maxLogEntries = max(maxLogEntries, 50)
    }

    public static func defaultStateDirectory() -> URL {
        let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Library/Application Support", isDirectory: true)
        return appSupport.appendingPathComponent("AlphaMac/agent-state", isDirectory: true)
    }
}

/// Launches and supervises the local `alpha/apps/agent` Node 26 daemon on `127.0.0.1:<port>`
/// using `policy.macos.json`, streaming ring-buffered stdout/stderr logs and shutting down
/// cleanly via `SIGTERM` on quit.
@MainActor
public final class AgentDaemonManager: ObservableObject {
    @Published public private(set) var state: AgentDaemonState = .stopped
    @Published public private(set) var logs: [DaemonLogEntry] = []
    @Published public private(set) var resolvedNodePath: String?
    @Published public private(set) var resolvedPolicyPath: String?
    @Published public private(set) var lastHealthCheckAt: Date?

    public let configuration: AgentDaemonConfiguration
    public private(set) var internalBearerToken: String

    private var process: Process?
    private var stdoutPipe: Pipe?
    private var stderrPipe: Pipe?
    private var healthPollTask: Task<Void, Never>?
    private var quickAskConversationId: String?

    public var loopbackBaseURL: URL {
        URL(string: "http://127.0.0.1:\(configuration.port)")!
    }

    public var localUpstream: LocalAgentUpstream {
        LocalAgentUpstream(baseURL: loopbackBaseURL, bearerToken: internalBearerToken)
    }

    public init(configuration: AgentDaemonConfiguration = AgentDaemonConfiguration()) {
        self.configuration = configuration
        self.internalBearerToken = TokenGenerator.generateBearerToken()
    }

    /// Resolve Node 26 executable path cleanly (preferring the pinned Node 26 binary, then PATH / Homebrew).
    public static func resolveNodeExecutable(override: URL? = nil) -> URL? {
        let fm = FileManager.default
        var candidates: [String] = []
        if let override {
            candidates.append(override.path)
        }
        if let envNode = ProcessInfo.processInfo.environment["ALPHA_NODE_BIN"], !envNode.isEmpty {
            candidates.append(envNode)
        }
        let home = fm.homeDirectoryForCurrentUser.path
        candidates.append("\(home)/Library/pnpm/nodejs/26.13.0/bin/node")

        // Also scan ~/Library/pnpm/nodejs/26.* for any installed Node 26 patch release.
        let pnpmNodeDir = "\(home)/Library/pnpm/nodejs"
        if let entries = try? fm.contentsOfDirectory(atPath: pnpmNodeDir) {
            for version in entries.filter({ $0.hasPrefix("26.") }).sorted().reversed() {
                candidates.append("\(pnpmNodeDir)/\(version)/bin/node")
            }
        }

        if let pathEnv = ProcessInfo.processInfo.environment["PATH"] {
            for dir in pathEnv.split(separator: ":") {
                candidates.append("\(dir)/node")
            }
        }
        candidates.append(contentsOf: [
            "/opt/homebrew/bin/node",
            "/usr/local/bin/node",
        ])

        for path in candidates where fm.isExecutableFile(atPath: path) {
            return URL(fileURLWithPath: path)
        }
        return nil
    }

    /// Locate `alpha/apps/agent` relative to configuration, environment, bundle resources, or repo tree.
    public static func resolveAgentDirectory(override: URL? = nil) -> URL? {
        let fm = FileManager.default
        var candidates: [URL] = []

        if let override {
            candidates.append(override)
        }
        if let envDir = ProcessInfo.processInfo.environment["ALPHA_AGENT_DIR"], !envDir.isEmpty {
            candidates.append(URL(fileURLWithPath: envDir, isDirectory: true))
        }
        if let bundledAgent = Bundle.main.resourceURL?.appendingPathComponent("agent", isDirectory: true) {
            candidates.append(bundledAgent)
        }

        // Walk upward from current working directory and executable directory to locate `apps/agent`.
        let roots = [
            URL(fileURLWithPath: fm.currentDirectoryPath, isDirectory: true),
            Bundle.main.bundleURL.deletingLastPathComponent(),
            URL(fileURLWithPath: CommandLine.arguments.first ?? "", isDirectory: false).deletingLastPathComponent(),
        ]
        for start in roots {
            var cursor = start.standardizedFileURL
            for _ in 0..<8 {
                candidates.append(cursor.appendingPathComponent("apps/agent", isDirectory: true))
                candidates.append(cursor.appendingPathComponent("agent", isDirectory: true))
                let parent = cursor.deletingLastPathComponent()
                if parent.path == cursor.path { break }
                cursor = parent
            }
        }

        for dir in candidates {
            let pkg = dir.appendingPathComponent("package.json")
            if fm.fileExists(atPath: pkg.path) {
                return dir.standardizedFileURL
            }
        }
        return nil
    }

    /// Locate `policy.macos.json` inside `apps/agent/host/` or bundled app resources.
    public static func resolvePolicyPath(override: URL? = nil, agentDirectory: URL? = nil) -> URL? {
        let fm = FileManager.default
        var candidates: [URL] = []
        if let override {
            candidates.append(override)
        }
        if let agentDirectory {
            candidates.append(agentDirectory.appendingPathComponent("host/policy.macos.json"))
        }
        if let bundled = Bundle.main.resourceURL?.appendingPathComponent("policy.macos.json") {
            candidates.append(bundled)
        }
        for url in candidates where fm.fileExists(atPath: url.path) {
            return url.standardizedFileURL
        }
        return nil
    }

    /// Start the supervised local agent daemon if not already running.
    public func start() {
        if case .running = state { return }
        if case .starting = state { return }

        guard let nodeURL = Self.resolveNodeExecutable(override: configuration.nodeExecutable) else {
            let msg = "Node 26 executable not found. Install Node 26 or set ALPHA_NODE_BIN."
            appendLog(.system, msg)
            state = .failed(msg)
            return
        }
        resolvedNodePath = nodeURL.path

        guard let agentDir = Self.resolveAgentDirectory(override: configuration.agentDirectory) else {
            let msg = "Could not locate alpha/apps/agent directory."
            appendLog(.system, msg)
            state = .failed(msg)
            return
        }

        let bundleEntry = agentDir.appendingPathComponent("dist/bundle/agent.mjs")
        guard FileManager.default.fileExists(atPath: bundleEntry.path) else {
            let msg = "Agent bundle missing at \(bundleEntry.path). Run pnpm --filter @repo/agent build."
            appendLog(.system, msg)
            state = .failed(msg)
            return
        }

        guard let policyURL = Self.resolvePolicyPath(override: configuration.policyPath, agentDirectory: agentDir) else {
            let msg = "policy.macos.json not found under \(agentDir.path)/host/."
            appendLog(.system, msg)
            state = .failed(msg)
            return
        }
        resolvedPolicyPath = policyURL.path

        do {
            try FileManager.default.createDirectory(at: configuration.stateDirectory, withIntermediateDirectories: true)
            let launchFile = try writeLaunchDocument(agentDir: agentDir, policyURL: policyURL)
            try launchProcess(nodeURL: nodeURL, bundleEntry: bundleEntry, launchFile: launchFile, agentDir: agentDir)
        } catch {
            let msg = "Failed to launch agent daemon: \(error.localizedDescription)"
            appendLog(.system, msg)
            state = .failed(msg)
        }
    }

    /// Restart the supervised agent daemon cleanly.
    public func restart() async {
        await stop()
        start()
    }

    /// Send clean `SIGTERM` to the agent daemon and wait up to 3 seconds before escalating to `SIGKILL`.
    public func stop() async {
        healthPollTask?.cancel()
        healthPollTask = nil

        guard let proc = process else {
            state = .stopped
            return
        }
        process = nil

        appendLog(.system, "Sending SIGTERM to agent daemon (pid \(proc.processIdentifier))…")
        if proc.isRunning {
            proc.terminate()
            let deadline = Date().addingTimeInterval(3.0)
            while proc.isRunning && Date() < deadline {
                try? await Task.sleep(nanoseconds: 50_000_000)
            }
            if proc.isRunning {
                appendLog(.system, "Daemon did not exit after SIGTERM; escalating to SIGKILL.")
                kill(proc.processIdentifier, SIGKILL)
            }
        }

        teardownPipes()
        state = .stopped
    }

    /// Synchronous clean `SIGTERM` shutdown for `NSApplicationDelegate.applicationWillTerminate`.
    public func stopSynchronouslyForTermination() {
        healthPollTask?.cancel()
        healthPollTask = nil
        guard let proc = process else { return }
        process = nil
        if proc.isRunning {
            proc.terminate()
            let deadline = Date().addingTimeInterval(1.5)
            while proc.isRunning && Date() < deadline {
                Thread.sleep(forTimeInterval: 0.05)
            }
            if proc.isRunning {
                kill(proc.processIdentifier, SIGKILL)
            }
        }
        teardownPipes()
        state = .stopped
    }

    public func clearLogs() {
        logs.removeAll()
    }

    /// Send a prompt directly to the local supervised agent daemon (used by the Floating Ask Alpha Pill)
    /// and stream incremental reply text chunks as they arrive.
    public func sendQuickPrompt(_ prompt: String) -> AsyncThrowingStream<String, Error> {
        let trimmed = prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        let baseURL = loopbackBaseURL
        let token = internalBearerToken
        let existingConversationId = quickAskConversationId

        return AsyncThrowingStream { continuation in
            let task = Task {
                do {
                    guard !trimmed.isEmpty else {
                        continuation.finish()
                        return
                    }

                    let convId: String
                    if let existingConversationId {
                        convId = existingConversationId
                    } else {
                        convId = try await Self.createConversation(baseURL: baseURL, token: token)
                        await MainActor.run { [weak self] in
                            self?.quickAskConversationId = convId
                        }
                    }

                    var req = URLRequest(url: baseURL.appendingPathComponent("api/conversations/\(convId)/messages/stream"))
                    req.httpMethod = "POST"
                    req.timeoutInterval = 120
                    req.setValue("application/json", forHTTPHeaderField: "Content-Type")
                    req.setValue("text/event-stream", forHTTPHeaderField: "Accept")
                    req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
                    req.httpBody = try JSONSerialization.data(withJSONObject: [
                        "text": trimmed,
                        "clientMessageId": UUID().uuidString,
                    ])

                    let (bytes, response) = try await URLSession.shared.bytes(for: req)
                    guard let httpResponse = response as? HTTPURLResponse else {
                        throw URLError(.badServerResponse)
                    }

                    if (200...299).contains(httpResponse.statusCode) {
                        var emittedAny = false
                        for try await line in bytes.lines {
                            if Task.isCancelled { break }
                            let trimmedLine = line.trimmingCharacters(in: .whitespaces)
                            guard trimmedLine.hasPrefix("data:") else { continue }
                            let payload = String(trimmedLine.dropFirst("data:".count)).trimmingCharacters(in: .whitespaces)
                            if payload == "[DONE]" || payload.isEmpty { continue }

                            if let chunk = Self.extractStreamText(from: payload), !chunk.isEmpty {
                                emittedAny = true
                                continuation.yield(chunk)
                            }
                        }
                        if !emittedAny {
                            let fallback = try await Self.fetchLatestAssistantReply(baseURL: baseURL, token: token, conversationId: convId)
                            if let fallback, !fallback.isEmpty {
                                continuation.yield(fallback)
                            }
                        }
                        continuation.finish()
                        return
                    }

                    // Fallback to non-streaming POST /api/conversations/{id}/messages
                    let reply = try await Self.sendNonStreamingMessage(baseURL: baseURL, token: token, conversationId: convId, text: trimmed)
                    if !reply.isEmpty {
                        continuation.yield(reply)
                    }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }

            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }

    // MARK: - Private Launch & Health Helpers

    private func writeLaunchDocument(agentDir: URL, policyURL: URL) throws -> URL {
        let policyData = try Data(contentsOf: policyURL)
        guard let rawPolicy = try JSONSerialization.jsonObject(with: policyData) as? [String: Any],
              let actionsObj = rawPolicy["actions"] as? [String: Any],
              let allowedActions = actionsObj["allowed"] as? [String],
              let pluginsObj = rawPolicy["plugins"] as? [String: Any],
              let loadPlugins = pluginsObj["load"] as? [String] else {
            throw NSError(domain: "AlphaMac", code: 1001, userInfo: [NSLocalizedDescriptionKey: "Invalid policy.macos.json structure"])
        }

        // Filter plugin list to plugins compiled into dist/bundle/manifest.json if present so the
        // prebuilt bundle boots cleanly while still declaring COMPUTER_USE_ENABLED=1.
        let bundledPackages = Self.readBundledPackages(agentDir: agentDir)
        let effectivePlugins: [String]
        if bundledPackages.isEmpty {
            effectivePlugins = loadPlugins
        } else {
            effectivePlugins = loadPlugins.filter { name in
                name.hasPrefix("@elizaos/agent/") || bundledPackages.contains(name)
            }
        }

        var policyPayload: [String: Any] = [
            "actions": ["allowed": allowedActions],
            "plugins": [
                "load": effectivePlugins,
                "product": pluginsObj["product"] as? String ?? "alpha-apps",
            ],
        ]
        if let product = pluginsObj["product"] as? String, !product.isEmpty {
            policyPayload["plugins"] = [
                "load": effectivePlugins.filter { $0 != product },
                "product": product,
            ]
        }

        let characterPayload = Self.readCharacter(agentDir: agentDir)

        var environment: [String: String] = [
            "COMPUTER_USE_ENABLED": "1",
            "ALPHA_MAC_HOST": "1",
            "ALPHA_AI_MODE": "local",
        ]
        if let desktopPolicyPath = resolvedPolicyPath {
            environment["ALPHA_MAC_POLICY_PATH"] = desktopPolicyPath
        }

        let launchDoc: [String: Any] = [
            "schema": 1,
            "character": characterPayload,
            "policy": policyPayload,
            "model": ["backend": "none"],
            "embeddings": "none",
            "persistMemory": true,
            "callerRole": "owner",
            "hostContextRevision": 1,
            "environment": environment,
        ]

        let launchURL = configuration.stateDirectory.appendingPathComponent("launch.macos.json")
        let encoded = try JSONSerialization.data(withJSONObject: launchDoc, options: [.prettyPrinted, .sortedKeys])
        try encoded.write(to: launchURL, options: .atomic)
        try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: launchURL.path)
        return launchURL
    }

    private func launchProcess(nodeURL: URL, bundleEntry: URL, launchFile: URL, agentDir: URL) throws {
        internalBearerToken = TokenGenerator.generateBearerToken()

        let proc = Process()
        proc.executableURL = nodeURL
        proc.currentDirectoryURL = agentDir
        proc.arguments = [
            bundleEntry.path,
            "serve",
            "--launch", launchFile.path,
            "--state", configuration.stateDirectory.path,
            "--http", "127.0.0.1:\(configuration.port)",
        ]

        var env = ProcessInfo.processInfo.environment
        let nodeBinDir = nodeURL.deletingLastPathComponent().path
        let existingPath = env["PATH"] ?? "/usr/bin:/bin:/usr/sbin:/sbin"
        env["PATH"] = "\(nodeBinDir):\(existingPath)"
        env["COMPUTER_USE_ENABLED"] = "1"
        env["ALPHA_POLICY_PATH"] = resolvedPolicyPath ?? ""
        proc.environment = env

        let stdinPipe = Pipe()
        let outPipe = Pipe()
        let errPipe = Pipe()
        proc.standardInput = stdinPipe
        proc.standardOutput = outPipe
        proc.standardError = errPipe

        self.stdoutPipe = outPipe
        self.stderrPipe = errPipe

        outPipe.fileHandleForReading.readabilityHandler = { [weak self] handle in
            let data = handle.availableData
            guard !data.isEmpty, let text = String(data: data, encoding: .utf8) else { return }
            Task { @MainActor [weak self] in
                self?.appendLines(.stdout, text)
            }
        }
        errPipe.fileHandleForReading.readabilityHandler = { [weak self] handle in
            let data = handle.availableData
            guard !data.isEmpty, let text = String(data: data, encoding: .utf8) else { return }
            Task { @MainActor [weak self] in
                self?.appendLines(.stderr, text)
            }
        }

        proc.terminationHandler = { [weak self] terminated in
            let code = terminated.terminationStatus
            let reason = terminated.terminationReason
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.teardownPipes()
                self.healthPollTask?.cancel()
                self.healthPollTask = nil
                if self.process === terminated {
                    self.process = nil
                    if reason == .exit && code == 0 {
                        self.state = .stopped
                        self.appendLog(.system, "Agent daemon exited cleanly (code 0).")
                    } else {
                        let msg = "Agent daemon exited (status \(code))."
                        self.state = .failed(msg)
                        self.appendLog(.system, msg)
                    }
                }
            }
        }

        state = .starting
        appendLog(.system, "Starting Alpha agent daemon on 127.0.0.1:\(configuration.port) using \(nodeURL.lastPathComponent)…")
        try proc.run()
        self.process = proc

        // Write single-line LaunchFrame to stdin and close write end so agent-host `readLaunch()` completes.
        let frameObj: [String: Any] = [
            "version": 1,
            "token": internalBearerToken,
            "epoch": 1,
        ]
        if let frameData = try? JSONSerialization.data(withJSONObject: frameObj) {
            var line = frameData
            line.append(0x0A)
            try? stdinPipe.fileHandleForWriting.write(contentsOf: line)
        }
        try? stdinPipe.fileHandleForWriting.close()

        startHealthPolling()
    }

    private func startHealthPolling() {
        healthPollTask?.cancel()
        let baseURL = loopbackBaseURL
        let token = internalBearerToken

        healthPollTask = Task { [weak self] in
            while !Task.isCancelled {
                var req = URLRequest(url: baseURL.appendingPathComponent("api/health"))
                req.timeoutInterval = 2.0
                req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")

                if let (data, response) = try? await URLSession.shared.data(for: req),
                   let http = response as? HTTPURLResponse,
                   (200...299).contains(http.statusCode) {
                    let ready = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["ready"] as? Bool ?? true
                    await MainActor.run { [weak self] in
                        guard let self, self.process?.isRunning == true else { return }
                        self.lastHealthCheckAt = Date()
                        if ready && self.state != .running {
                            self.state = .running
                            self.appendLog(.system, "Agent daemon healthy on 127.0.0.1:\(self.configuration.port).")
                        }
                    }
                    try? await Task.sleep(nanoseconds: 5_000_000_000)
                } else {
                    try? await Task.sleep(nanoseconds: 500_000_000)
                }
            }
        }
    }

    private func teardownPipes() {
        stdoutPipe?.fileHandleForReading.readabilityHandler = nil
        stderrPipe?.fileHandleForReading.readabilityHandler = nil
        stdoutPipe = nil
        stderrPipe = nil
    }

    private func appendLines(_ stream: DaemonLogEntry.StreamKind, _ raw: String) {
        let lines = raw.split(whereSeparator: \.isNewline)
        for line in lines {
            appendLog(stream, String(line))
        }
    }

    private func appendLog(_ stream: DaemonLogEntry.StreamKind, _ message: String) {
        logs.append(DaemonLogEntry(stream: stream, message: message))
        if logs.count > configuration.maxLogEntries {
            logs.removeFirst(logs.count - configuration.maxLogEntries)
        }
    }

    private static func readBundledPackages(agentDir: URL) -> Set<String> {
        let manifestURL = agentDir.appendingPathComponent("dist/bundle/manifest.json")
        guard let data = try? Data(contentsOf: manifestURL),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let packages = json["packages"] as? [[String: Any]] else {
            return []
        }
        return Set(packages.compactMap { $0["name"] as? String })
    }

    private static func readCharacter(agentDir: URL) -> [String: Any] {
        let charURL = agentDir.appendingPathComponent("host/character.json")
        if let data = try? Data(contentsOf: charURL),
           let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            return json
        }
        return [
            "name": "Alpha",
            "system": "You are Alpha running natively on macOS with desktop Computer Use and local developer tools.",
            "bio": ["Native macOS desktop assistant built into AlphaMac."],
        ]
    }

    private static func createConversation(baseURL: URL, token: String) async throws -> String {
        var req = URLRequest(url: baseURL.appendingPathComponent("api/conversations"))
        req.httpMethod = "POST"
        req.timeoutInterval = 15
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req.httpBody = try JSONSerialization.data(withJSONObject: ["title": "Quick Ask (macOS)"])

        let (data, response) = try await URLSession.shared.data(for: req)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw URLError(.cannotConnectToHost)
        }
        if let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            if let id = obj["id"] as? String { return id }
            if let conv = obj["conversation"] as? [String: Any], let id = conv["id"] as? String { return id }
        }
        return "mac-quick-ask"
    }

    private static func sendNonStreamingMessage(
        baseURL: URL,
        token: String,
        conversationId: String,
        text: String
    ) async throws -> String {
        var req = URLRequest(url: baseURL.appendingPathComponent("api/conversations/\(conversationId)/messages"))
        req.httpMethod = "POST"
        req.timeoutInterval = 60
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req.httpBody = try JSONSerialization.data(withJSONObject: ["text": text])

        let (data, response) = try await URLSession.shared.data(for: req)
        guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            throw NSError(domain: "AlphaMac", code: status, userInfo: [NSLocalizedDescriptionKey: "Agent returned HTTP \(status)"])
        }
        if let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            if let text = json["text"] as? String { return text }
            if let reply = json["reply"] as? [String: Any], let text = reply["text"] as? String { return text }
            if let msg = json["message"] as? [String: Any], let text = msg["text"] as? String { return text }
        }
        return String(data: data, encoding: .utf8) ?? ""
    }

    private static func fetchLatestAssistantReply(baseURL: URL, token: String, conversationId: String) async throws -> String? {
        var req = URLRequest(url: baseURL.appendingPathComponent("api/conversations/\(conversationId)/messages"))
        req.httpMethod = "GET"
        req.timeoutInterval = 15
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        let (data, _) = try await URLSession.shared.data(for: req)
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let messages = json["messages"] as? [[String: Any]] else {
            return nil
        }
        for msg in messages.reversed() {
            let role = (msg["role"] as? String)?.lowercased() ?? ""
            if role == "assistant", let text = msg["text"] as? String, !text.isEmpty {
                return text
            }
        }
        return nil
    }

    private static func extractStreamText(from jsonLine: String) -> String? {
        guard let data = jsonLine.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return nil
        }
        if let delta = obj["delta"] as? String { return delta }
        if let token = obj["token"] as? String { return token }
        if let text = obj["text"] as? String { return text }
        if let content = obj["content"] as? String { return content }
        if let payload = obj["payload"] as? [String: Any] {
            if let delta = payload["delta"] as? String { return delta }
            if let text = payload["text"] as? String { return text }
        }
        return nil
    }
}
