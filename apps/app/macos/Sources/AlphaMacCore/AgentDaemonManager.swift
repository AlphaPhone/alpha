import Combine
import Foundation
import Security

/// Resolved Direct-Key (`own-key`) provider configuration passed to `alpha/apps/agent` via
/// `launch.macos.json` (`model.backend = "own-key"`) and stdin `LaunchFrame.credential`.
public struct DirectKeyLaunchConfig: Equatable, Sendable {
    public let apiKey: String
    public let baseUrl: String
    public let smallModel: String
    public let largeModel: String

    public static let defaultCerebrasBaseUrl = "https://api.cerebras.ai/v1"
    public static let defaultCerebrasModel = "qwen-3.8-27b"
    public static let keychainService = "ai.eliza.alpha.mac.direct-key"
    public static let keychainAccount = "cerebras-api-key"

    public init(
        apiKey: String,
        baseUrl: String = DirectKeyLaunchConfig.defaultCerebrasBaseUrl,
        smallModel: String = DirectKeyLaunchConfig.defaultCerebrasModel,
        largeModel: String = DirectKeyLaunchConfig.defaultCerebrasModel
    ) {
        self.apiKey = apiKey
        self.baseUrl = baseUrl
        self.smallModel = smallModel
        self.largeModel = largeModel
    }

    /// Default path for optional user-configured Direct-Key metadata (`~/.alpha/direct-key.json`).
    public static func defaultConfigFileURL() -> URL {
        FileManager.default.homeDirectoryForCurrentUser
            .appendingPathComponent(".alpha", isDirectory: true)
            .appendingPathComponent("direct-key.json", isDirectory: false)
    }

    /// Matches upstream `launch.schema.vibe` / `binding.vibe` bearer key constraints (printable ASCII, 8..1024 units).
    public static func isValidBearerKey(_ raw: String) -> Bool {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count >= 8, trimmed.count <= 1024 else { return false }
        return trimmed.unicodeScalars.allSatisfy { scalar in
            scalar.value >= 0x21 && scalar.value <= 0x7E
        }
    }

    /// Matches upstream `launch.schema.vibe` `HttpsUrl` (`^https://[^\s?#@]+$`).
    public static func isValidOwnKeyBaseUrl(_ raw: String) -> Bool {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.hasPrefix("https://"),
              !trimmed.contains("?"),
              !trimmed.contains("#"),
              !trimmed.contains("@"),
              trimmed.rangeOfCharacter(from: .whitespacesAndNewlines) == nil,
              let url = URL(string: trimmed),
              let host = url.host,
              !host.isEmpty else {
            return false
        }
        return true
    }

    /// Read an optional Direct-Key API key stored in the user's macOS Keychain.
    public static func readApiKeyFromKeychain(
        service: String = DirectKeyLaunchConfig.keychainService,
        account: String = DirectKeyLaunchConfig.keychainAccount
    ) -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        guard status == errSecSuccess,
              let data = result as? Data,
              let value = String(data: data, encoding: .utf8) else {
            return nil
        }
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }

    /// Persist a Direct-Key API key into the user's macOS Keychain (replacing any prior value).
    public static func saveApiKeyToKeychain(
        _ apiKey: String,
        service: String = DirectKeyLaunchConfig.keychainService,
        account: String = DirectKeyLaunchConfig.keychainAccount
    ) throws {
        let trimmed = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isValidBearerKey(trimmed) else {
            throw NSError(
                domain: "AlphaMac",
                code: 1002,
                userInfo: [NSLocalizedDescriptionKey: "Invalid Direct-Key API key format."]
            )
        }
        let encoded = Data(trimmed.utf8)
        let matchQuery: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        SecItemDelete(matchQuery as CFDictionary)
        var addQuery = matchQuery
        addQuery[kSecValueData as String] = encoded
        addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        let status = SecItemAdd(addQuery as CFDictionary, nil)
        guard status == errSecSuccess else {
            throw NSError(
                domain: NSOSStatusErrorDomain,
                code: Int(status),
                userInfo: [NSLocalizedDescriptionKey: "Failed to save Direct-Key API key in macOS Keychain (OSStatus \(status))."]
            )
        }
    }

    /// Delete any Direct-Key API key stored in the user's macOS Keychain.
    public static func deleteApiKeyFromKeychain(
        service: String = DirectKeyLaunchConfig.keychainService,
        account: String = DirectKeyLaunchConfig.keychainAccount
    ) {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        SecItemDelete(query as CFDictionary)
    }

    /// Resolve optional Direct-Key launch config from explicit override, environment (`CEREBRAS_API_KEY`),
    /// macOS Keychain, and/or `~/.alpha/direct-key.json`. Returns `nil` when unconfigured or invalid.
    public static func resolve(
        override: DirectKeyLaunchConfig? = nil,
        environment: [String: String] = ProcessInfo.processInfo.environment,
        configFileURL: URL? = nil,
        includeKeychain: Bool = true
    ) -> DirectKeyLaunchConfig? {
        if let override {
            return validated(
                apiKey: override.apiKey,
                baseUrl: override.baseUrl,
                smallModel: override.smallModel,
                largeModel: override.largeModel
            )
        }

        if let envKey = nonEmpty(environment["CEREBRAS_API_KEY"]) ?? nonEmpty(environment["ALPHA_OWN_KEY_API_KEY"]) {
            let baseUrl = nonEmpty(environment["ALPHA_OWN_KEY_BASE_URL"])
                ?? nonEmpty(environment["CEREBRAS_BASE_URL"])
                ?? defaultCerebrasBaseUrl
            let fallbackModel = nonEmpty(environment["CEREBRAS_MODEL"])
                ?? nonEmpty(environment["ALPHA_OWN_KEY_MODEL"])
                ?? defaultCerebrasModel
            let smallModel = nonEmpty(environment["ALPHA_OWN_KEY_SMALL_MODEL"])
                ?? nonEmpty(environment["CEREBRAS_SMALL_MODEL"])
                ?? fallbackModel
            let largeModel = nonEmpty(environment["ALPHA_OWN_KEY_LARGE_MODEL"])
                ?? nonEmpty(environment["CEREBRAS_LARGE_MODEL"])
                ?? fallbackModel
            return validated(apiKey: envKey, baseUrl: baseUrl, smallModel: smallModel, largeModel: largeModel)
        }

        let fileURL = configFileURL ?? defaultConfigFileURL()
        let filePayload = readConfigFile(at: fileURL)
        if let enabled = filePayload?["enabled"] as? Bool, !enabled {
            return nil
        }

        let provider = nonEmpty(filePayload?["provider"] as? String)?.lowercased() ?? "cerebras"
        let defaultBase = defaultBaseUrl(for: provider)
        let defaultModel = defaultModelName(for: provider)

        let baseUrl = nonEmpty(filePayload?["baseUrl"] as? String)
            ?? nonEmpty(filePayload?["ownKeyBaseUrl"] as? String)
            ?? defaultBase
        let modelFallback = nonEmpty(filePayload?["model"] as? String) ?? defaultModel
        let smallModel = nonEmpty(filePayload?["smallModel"] as? String)
            ?? nonEmpty(filePayload?["ownKeySmall"] as? String)
            ?? modelFallback
        let largeModel = nonEmpty(filePayload?["largeModel"] as? String)
            ?? nonEmpty(filePayload?["ownKeyLarge"] as? String)
            ?? modelFallback

        let keychainKey = includeKeychain ? readApiKeyFromKeychain() : nil
        let fileKey = nonEmpty(filePayload?["apiKey"] as? String)
        guard let resolvedKey = keychainKey ?? fileKey else {
            return nil
        }
        return validated(apiKey: resolvedKey, baseUrl: baseUrl, smallModel: smallModel, largeModel: largeModel)
    }

    private static func validated(
        apiKey: String,
        baseUrl: String,
        smallModel: String,
        largeModel: String
    ) -> DirectKeyLaunchConfig? {
        let trimmedKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        let normalizedUrl = trimTrailingSlashes(baseUrl.trimmingCharacters(in: .whitespacesAndNewlines))
        let trimmedSmall = smallModel.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedLarge = largeModel.trimmingCharacters(in: .whitespacesAndNewlines)
        guard isValidBearerKey(trimmedKey),
              isValidOwnKeyBaseUrl(normalizedUrl),
              !trimmedSmall.isEmpty,
              !trimmedLarge.isEmpty else {
            return nil
        }
        return DirectKeyLaunchConfig(
            apiKey: trimmedKey,
            baseUrl: normalizedUrl,
            smallModel: trimmedSmall,
            largeModel: trimmedLarge
        )
    }

    private static func readConfigFile(at url: URL) -> [String: Any]? {
        guard let data = try? Data(contentsOf: url),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return nil
        }
        return json
    }

    private static func defaultBaseUrl(for provider: String) -> String {
        switch provider {
        case "openai": return "https://api.openai.com/v1"
        case "openrouter": return "https://openrouter.ai/api/v1"
        default: return defaultCerebrasBaseUrl
        }
    }

    private static func defaultModelName(for provider: String) -> String {
        switch provider {
        case "openai": return "gpt-4o-mini"
        case "openrouter": return "openai/gpt-4o-mini"
        default: return defaultCerebrasModel
        }
    }

    private static func nonEmpty(_ raw: String?) -> String? {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }
        return trimmed
    }

    private static func trimTrailingSlashes(_ value: String) -> String {
        var result = value
        while result.hasSuffix("/") {
            result.removeLast()
        }
        return result
    }
}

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
    public let directKeyConfigFile: URL?
    public let directKeyOverride: DirectKeyLaunchConfig?
    public let useKeychainForDirectKey: Bool

    public init(
        port: UInt16 = 18420,
        agentDirectory: URL? = nil,
        policyPath: URL? = nil,
        stateDirectory: URL = AgentDaemonConfiguration.defaultStateDirectory(),
        nodeExecutable: URL? = nil,
        maxLogEntries: Int = 500,
        directKeyConfigFile: URL? = nil,
        directKeyOverride: DirectKeyLaunchConfig? = nil,
        useKeychainForDirectKey: Bool = true
    ) {
        self.port = port
        self.agentDirectory = agentDirectory
        self.policyPath = policyPath
        self.stateDirectory = stateDirectory
        self.nodeExecutable = nodeExecutable
        self.maxLogEntries = max(maxLogEntries, 50)
        self.directKeyConfigFile = directKeyConfigFile
        self.directKeyOverride = directKeyOverride
        self.useKeychainForDirectKey = useKeychainForDirectKey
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
    @Published public private(set) var activeDirectKeyModel: String?

    public let configuration: AgentDaemonConfiguration
    public private(set) var internalBearerToken: String

    private var process: Process?
    private var stdoutPipe: Pipe?
    private var stderrPipe: Pipe?
    private var healthPollTask: Task<Void, Never>?
    private var stopTask: Task<Void, Never>?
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
            try Self.ensurePrivateStateDirectory(configuration.stateDirectory)
            let directKey = DirectKeyLaunchConfig.resolve(
                override: configuration.directKeyOverride,
                configFileURL: configuration.directKeyConfigFile,
                includeKeychain: configuration.useKeychainForDirectKey
            )
            activeDirectKeyModel = directKey?.largeModel
            if let directKey {
                appendLog(.system, "Direct-Key own-key backend configured (\(directKey.baseUrl), model \(directKey.largeModel)).")
            }
            let launchFile = try writeLaunchDocument(agentDir: agentDir, policyURL: policyURL, directKey: directKey)
            try launchProcess(
                nodeURL: nodeURL,
                bundleEntry: bundleEntry,
                launchFile: launchFile,
                agentDir: agentDir,
                directKey: directKey
            )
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
    /// A call made while the daemon is already stopping waits for that same stop.
    public func stop() async {
        if stopTask == nil {
            stopTask = Task {
                await stopProcess()
                stopTask = nil
            }
        }
        await stopTask?.value
    }

    private func stopProcess() async {
        healthPollTask?.cancel()
        healthPollTask = nil

        guard let proc = process else {
            state = .stopped
            return
        }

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
                while proc.isRunning {
                    try? await Task.sleep(nanoseconds: 50_000_000)
                }
            }
        }

        process = nil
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

    public enum QuickReplyUpdate: Sendable, Equatable {
        case progress(String)
        case append(String)
        case replace(String)
        case done(String)
    }

    /// Send a prompt directly to the local supervised agent daemon (used by the Floating Ask Alpha Pill)
    /// and stream incremental reply text chunks as they arrive.
    public func sendQuickPrompt(_ prompt: String) -> AsyncThrowingStream<QuickReplyUpdate, Error> {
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
                    req.timeoutInterval = 300
                    req.setValue("application/json", forHTTPHeaderField: "Content-Type")
                    req.setValue("text/event-stream", forHTTPHeaderField: "Accept")
                    req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
                    let body = try JSONSerialization.data(withJSONObject: [
                        "text": trimmed,
                        "clientMessageId": UUID().uuidString,
                    ])
                    req.httpBody = body

                    let (bytes, response) = try await URLSession.shared.bytes(for: req)
                    guard let httpResponse = response as? HTTPURLResponse else {
                        throw URLError(.badServerResponse)
                    }

                    if (200...299).contains(httpResponse.statusCode) {
                        var reader = QuickReplyReader(prompt: trimmed)
                        for try await line in bytes.lines {
                            try Task.checkCancellation()
                            let trimmedLine = line.trimmingCharacters(in: .whitespaces)
                            guard trimmedLine.hasPrefix("data:") else { continue }
                            let payload = String(trimmedLine.dropFirst("data:".count)).trimmingCharacters(in: .whitespaces)
                            if payload == "[DONE]" {
                                continuation.finish()
                                return
                            }
                            if let update = try reader.update(from: payload) {
                                continuation.yield(update)
                                if case .done = update {
                                    continuation.finish()
                                    return
                                }
                            }
                        }
                    } else if ![404, 405, 406, 415, 501].contains(httpResponse.statusCode) {
                        throw NSError(domain: "AlphaMac", code: httpResponse.statusCode,
                                      userInfo: [NSLocalizedDescriptionKey: "Agent returned HTTP \(httpResponse.statusCode)"])
                    }

                    try Task.checkCancellation()
                    let reply = try await Self.sendNonStreamingMessage(baseURL: baseURL, token: token, conversationId: convId, body: body)
                    if !reply.isEmpty {
                        continuation.yield(.replace(reply))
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

    /// Create `stateDirectory` (if needed) and enforce `0700` POSIX permissions so `agent-host`
    /// `claimDeviceState` accepts it without exiting 74 (`BootFailed { cause: "Storage" }`).
    nonisolated public static func ensurePrivateStateDirectory(_ directory: URL) throws {
        let fm = FileManager.default
        try fm.createDirectory(
            at: directory,
            withIntermediateDirectories: true,
            attributes: [.posixPermissions: 0o700]
        )
        try fm.setAttributes([.posixPermissions: 0o700], ofItemAtPath: directory.path)
    }

    /// Build a schema-valid `LaunchDocument` dictionary for `alpha/apps/agent`, writing
    /// `model: { backend: "own-key", ownKeyBaseUrl, ownKeySmall, ownKeyLarge }` when Direct-Key
    /// is configured and falling back to `model: { backend: "none" }` otherwise. Never embeds API keys.
    nonisolated public static func buildLaunchDocument(
        policyData: Data,
        agentDir: URL,
        desktopPolicyPath: String? = nil,
        directKey: DirectKeyLaunchConfig? = nil
    ) throws -> [String: Any] {
        guard let rawPolicy = try JSONSerialization.jsonObject(with: policyData) as? [String: Any],
              let actionsObj = rawPolicy["actions"] as? [String: Any],
              let allowedActions = actionsObj["allowed"] as? [String],
              let pluginsObj = rawPolicy["plugins"] as? [String: Any],
              let loadPlugins = pluginsObj["load"] as? [String] else {
            throw NSError(domain: "AlphaMac", code: 1001, userInfo: [NSLocalizedDescriptionKey: "Invalid policy.macos.json structure"])
        }

        // Filter plugin list and allowed actions against dist/bundle/manifest.json if present so the
        // prebuilt bundle boots cleanly without StaleAllowlist (exit 78) while still declaring
        // COMPUTER_USE_ENABLED=1.
        let manifest = Self.readBundleManifest(agentDir: agentDir)
        let effectivePlugins: [String]
        if manifest.packages.isEmpty {
            effectivePlugins = loadPlugins
        } else {
            effectivePlugins = loadPlugins.filter { name in
                name.hasPrefix("@elizaos/agent/") || manifest.packages.contains(name)
            }
        }

        let effectiveAllowedActions: [String]
        if manifest.actions.isEmpty {
            effectiveAllowedActions = allowedActions
        } else {
            let supportedActions = manifest.actions.union(Self.builtInMessageActions)
            effectiveAllowedActions = allowedActions.filter { supportedActions.contains($0) }
        }

        var policyPayload: [String: Any] = [
            "actions": ["allowed": effectiveAllowedActions],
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
            "ALPHA_AI_MODE": directKey != nil ? "own-key" : "local",
        ]
        if let desktopPolicyPath {
            environment["ALPHA_MAC_POLICY_PATH"] = desktopPolicyPath
        }

        let modelPayload: [String: Any]
        if let directKey {
            modelPayload = [
                "backend": "own-key",
                "ownKeyBaseUrl": directKey.baseUrl,
                "ownKeySmall": directKey.smallModel,
                "ownKeyLarge": directKey.largeModel,
            ]
        } else {
            modelPayload = ["backend": "none"]
        }

        return [
            "schema": 1,
            "character": characterPayload,
            "policy": policyPayload,
            "model": modelPayload,
            "embeddings": "none",
            "persistMemory": true,
            "callerRole": "owner",
            "hostContextRevision": 1,
            "environment": environment,
        ]
    }

    /// Build the single-line stdin `LaunchFrame` dictionary matching `launch.schema.vibe`,
    /// attaching `credential: { version: 1, value: apiKey }` when Direct-Key is configured.
    nonisolated public static func buildLaunchFrame(
        token: String,
        epoch: Int = 1,
        directKey: DirectKeyLaunchConfig? = nil
    ) -> [String: Any] {
        var frameObj: [String: Any] = [
            "version": 1,
            "token": token,
            "epoch": max(epoch, 1),
        ]
        if let directKey {
            frameObj["credential"] = [
                "version": 1,
                "value": directKey.apiKey,
            ]
        }
        return frameObj
    }

    // MARK: - Private Launch & Health Helpers

    private func writeLaunchDocument(
        agentDir: URL,
        policyURL: URL,
        directKey: DirectKeyLaunchConfig?
    ) throws -> URL {
        let policyData = try Data(contentsOf: policyURL)
        let launchDoc = try Self.buildLaunchDocument(
            policyData: policyData,
            agentDir: agentDir,
            desktopPolicyPath: resolvedPolicyPath,
            directKey: directKey
        )

        let launchURL = configuration.stateDirectory.appendingPathComponent("launch.macos.json")
        let encoded = try JSONSerialization.data(withJSONObject: launchDoc, options: [.prettyPrinted, .sortedKeys])
        try encoded.write(to: launchURL, options: .atomic)
        try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: launchURL.path)
        return launchURL
    }

    private func launchProcess(
        nodeURL: URL,
        bundleEntry: URL,
        launchFile: URL,
        agentDir: URL,
        directKey: DirectKeyLaunchConfig?
    ) throws {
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
                guard let self, self.process === terminated, self.stopTask == nil else { return }
                self.process = nil
                self.teardownPipes()
                self.healthPollTask?.cancel()
                self.healthPollTask = nil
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

        state = .starting
        appendLog(.system, "Starting Alpha agent daemon on 127.0.0.1:\(configuration.port) using \(nodeURL.lastPathComponent)…")
        try proc.run()
        self.process = proc

        // Write single-line LaunchFrame to stdin and close write end so agent-host `readLaunch()` completes.
        let frameObj = Self.buildLaunchFrame(
            token: internalBearerToken,
            epoch: 1,
            directKey: directKey
        )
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

    nonisolated private static let builtInMessageActions: Set<String> = ["REPLY", "IGNORE", "NONE"]

    nonisolated private static func readBundleManifest(agentDir: URL) -> (packages: Set<String>, actions: Set<String>) {
        let manifestURL = agentDir.appendingPathComponent("dist/bundle/manifest.json")
        guard let data = try? Data(contentsOf: manifestURL),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return ([], [])
        }
        var packages = Set<String>()
        if let packageEntries = json["packages"] as? [[String: Any]] {
            packages.formUnion(packageEntries.compactMap { ($0["name"] as? String).flatMap { $0.isEmpty ? nil : $0 } })
        }
        if let pluginNames = json["plugins"] as? [String] {
            packages.formUnion(pluginNames.filter { !$0.isEmpty })
        }
        if let productPlugin = json["productPlugin"] as? String, !productPlugin.isEmpty {
            packages.insert(productPlugin)
        }

        var actions = Set<String>()
        if let actionEntries = json["actions"] as? [[String: Any]] {
            actions.formUnion(actionEntries.compactMap { ($0["name"] as? String).flatMap { $0.isEmpty ? nil : $0 } })
        }
        return (packages, actions)
    }

    nonisolated private static func readCharacter(agentDir: URL) -> [String: Any] {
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
        body: Data
    ) async throws -> String {
        var req = URLRequest(url: baseURL.appendingPathComponent("api/conversations/\(conversationId)/messages"))
        req.httpMethod = "POST"
        req.timeoutInterval = 60
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req.httpBody = body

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

    struct QuickReplyReader {
        let quiet: Bool
        private var acknowledged = false
        private var sawTool = false
        private var showingReply = false
        private var stepCount = 0

        init(prompt: String) {
            quiet = prompt.range(of: #"\b(?:quietly|silently|in silence|without (?:speaking|saying anything|(?:an? |any )?(?:acknowledg(?:e)?ment|cue|narration|commentary))|no (?:acknowledg(?:e)?ment|cue|narration|commentary)|(?:do not|don['’]t) (?:acknowledge|narrate|say anything))\b"#, options: [.regularExpression, .caseInsensitive]) != nil
        }

        mutating func update(from jsonLine: String) throws -> QuickReplyUpdate? {
            guard let data = jsonLine.data(using: .utf8),
                  let frame = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                  frame["provisional"] as? Bool != true else { return nil }
            switch frame["type"] as? String {
            case "error": throw URLError(.badServerResponse)
            case "tool":
                sawTool = true
                return nil
            case "acknowledgment":
                guard !quiet, !acknowledged, !sawTool, stepCount == 0, !showingReply, let text = frame["text"] as? String,
                      !text.isEmpty, text.count <= 120 else { return nil }
                acknowledged = true
                return .progress(text)
            case "steps":
                guard !quiet, !showingReply, let steps = frame["steps"] as? [[String: String]], steps.count > stepCount else { return nil }
                stepCount = steps.count
                guard let next = steps.last, next["status"] == "running", let previous = steps.dropLast().last,
                      steps.dropLast().allSatisfy({ ["done", "not_done", "proposed"].contains($0["status"] ?? "") }) else { return nil }
                let outcome: String
                switch previous["status"] {
                case "not_done": outcome = "That step didn’t finish."
                case "proposed": outcome = previous["name"] == "VIEWS" ? "The view is ready to open." : "I’ve prepared that action."
                default: outcome = "I’ve finished that step."
                }
                let label = next["label"] ?? ""
                let intent = label.hasPrefix("Using ") && label.count > 6
                    ? (next["name"] == "VIEWS" ? "open " : "work in ") + String(label.dropFirst(6))
                    : "work on the next step"
                return .progress("\(outcome) Next I’ll \(intent).")
            case "done":
                showingReply = true
                if frame["failureKind"] is String, (frame["fullText"] as? String ?? "").isEmpty { throw URLError(.badServerResponse) }
                return (frame["fullText"] as? String ?? frame["text"] as? String).map(QuickReplyUpdate.done)
            case "token", "reply_ready":
                showingReply = showingReply || (frame["type"] as? String) == "reply_ready" || !((frame["fullText"] ?? frame["text"]) as? String ?? "").isEmpty
                if let full = frame["fullText"] as? String { return .replace(full) }
                return (frame["text"] as? String).map(QuickReplyUpdate.append)
            case nil, "delta", "chunk":
                let payload = frame["payload"] as? [String: Any]
                for key in ["delta", "token", "text", "content"] {
                    if let text = frame[key] as? String { return .append(text) }
                }
                return (payload?["delta"] as? String ?? payload?["text"] as? String).map(QuickReplyUpdate.append)
            default: return nil
            }
        }
    }
}
