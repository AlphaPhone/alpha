import Foundation
import XCTest
@testable import AlphaMacCore

final class AgentDaemonDirectKeyTests: XCTestCase {

    func testQuickAskProgressStaysSeparateFromTheFinalReply() throws {
        func steps(_ statuses: String...) throws -> String {
            let rows = statuses.enumerated().map { index, status in
                ["name": index == 2 ? "VIEWS" : "NOTES_CREATE", "label": index == 2 ? "Using Maps" : "Using Notes", "status": status]
            }
            let data = try JSONSerialization.data(withJSONObject: ["type": "steps", "steps": rows])
            return String(decoding: data, as: UTF8.self)
        }
        let cue = #"{"type":"acknowledgment","text":"Sure."}"#
        let failed = try steps("done", "not_done", "running")
        let frames = try [
            cue, cue, steps("running", "running"), steps("done", "running"), failed, failed,
            steps("done", "not_done", "proposed", "running"), steps("done", "not_done", "proposed", "proposed", "running"),
            steps("done", "not_done", "proposed", "proposed", "done", "running"),
            #"{"type":"token","text":"draft","provisional":true}"#, #"{"type":"token","text":"Ready"}"#,
            #"{"type":"done","fullText":"Ready to open."}"#, steps("done", "done", "done", "done", "done", "done", "running"),
        ]
        var reader = AgentDaemonManager.QuickReplyReader(prompt: "Check Maps")
        XCTAssertEqual(try frames.compactMap { try reader.update(from: $0) }, [
            .progress("Sure."), .progress("That step didn’t finish. Next I’ll open Maps."),
            .progress("The view is ready to open. Next I’ll work in Notes."), .progress("I’ve prepared that action. Next I’ll work in Notes."),
            .progress("I’ve finished that step. Next I’ll work in Notes."), .append("Ready"), .done("Ready to open."),
        ])
        var quiet = AgentDaemonManager.QuickReplyReader(prompt: "Check Maps without commentary")
        XCTAssertEqual(try [cue, failed].compactMap { try quiet.update(from: $0) }, [])
    }

    private func alphaRootURL() -> URL {
        // Tests live at: <alpha>/apps/app/macos/Tests/AlphaMacCoreTests/AgentDaemonDirectKeyTests.swift
        let fileURL = URL(fileURLWithPath: #filePath)
        return fileURL
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
    }

    func testResolveDirectKeyFromEnvironmentDefaultsAndOverrides() {
        let envDefaults = ["CEREBRAS_API_KEY": "csk-test-cerebras-12345678"]
        let resolved = DirectKeyLaunchConfig.resolve(
            environment: envDefaults,
            configFileURL: URL(fileURLWithPath: "/nonexistent/direct-key.json"),
            includeKeychain: false
        )
        XCTAssertEqual(
            resolved,
            DirectKeyLaunchConfig(
                apiKey: "csk-test-cerebras-12345678",
                baseUrl: "https://api.cerebras.ai/v1",
                smallModel: "qwen-3.8-27b",
                largeModel: "qwen-3.8-27b"
            )
        )

        let envCustom = [
            "CEREBRAS_API_KEY": "csk-custom-key-87654321",
            "ALPHA_OWN_KEY_BASE_URL": "https://api.cerebras.ai/v1/",
            "CEREBRAS_SMALL_MODEL": "gemma-4-31b",
            "CEREBRAS_LARGE_MODEL": "qwen-3.8-27b",
        ]
        let resolvedCustom = DirectKeyLaunchConfig.resolve(
            environment: envCustom,
            configFileURL: URL(fileURLWithPath: "/nonexistent/direct-key.json"),
            includeKeychain: false
        )
        XCTAssertEqual(resolvedCustom?.baseUrl, "https://api.cerebras.ai/v1")
        XCTAssertEqual(resolvedCustom?.smallModel, "gemma-4-31b")
        XCTAssertEqual(resolvedCustom?.largeModel, "qwen-3.8-27b")

        let invalidShortKey = DirectKeyLaunchConfig.resolve(
            environment: ["CEREBRAS_API_KEY": "short"],
            configFileURL: URL(fileURLWithPath: "/nonexistent/direct-key.json"),
            includeKeychain: false
        )
        XCTAssertNil(invalidShortKey)

        let invalidHttpUrl = DirectKeyLaunchConfig.resolve(
            environment: [
                "CEREBRAS_API_KEY": "csk-valid-key-12345678",
                "ALPHA_OWN_KEY_BASE_URL": "http://insecure.example.com/v1",
            ],
            configFileURL: URL(fileURLWithPath: "/nonexistent/direct-key.json"),
            includeKeychain: false
        )
        XCTAssertNil(invalidHttpUrl)
    }

    func testResolveDirectKeyFromJsonConfigFileAndDisabledToggle() throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("alpha-direct-key-test-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let configURL = tempDir.appendingPathComponent("direct-key.json")
        let enabledJson: [String: Any] = [
            "enabled": true,
            "provider": "openai",
            "model": "gpt-4o-mini",
            "apiKey": "sk-file-test-key-12345678",
        ]
        let enabledData = try JSONSerialization.data(withJSONObject: enabledJson)
        try enabledData.write(to: configURL)

        let resolved = DirectKeyLaunchConfig.resolve(
            environment: [:],
            configFileURL: configURL,
            includeKeychain: false
        )
        XCTAssertEqual(
            resolved,
            DirectKeyLaunchConfig(
                apiKey: "sk-file-test-key-12345678",
                baseUrl: "https://api.openai.com/v1",
                smallModel: "gpt-4o-mini",
                largeModel: "gpt-4o-mini"
            )
        )

        let disabledJson: [String: Any] = [
            "enabled": false,
            "provider": "cerebras",
            "apiKey": "csk-disabled-key-12345678",
        ]
        try JSONSerialization.data(withJSONObject: disabledJson).write(to: configURL)
        let resolvedDisabled = DirectKeyLaunchConfig.resolve(
            environment: [:],
            configFileURL: configURL,
            includeKeychain: false
        )
        XCTAssertNil(resolvedDisabled)
    }

    func testLaunchDocumentAndLaunchFrameMatchUpstreamOwnKeyAndNoneContracts() throws {
        let agentDir = alphaRootURL().appendingPathComponent("apps/agent", isDirectory: true)
        let policyURL = agentDir.appendingPathComponent("host/policy.macos.json")
        let policyData = try Data(contentsOf: policyURL)

        let directKey = DirectKeyLaunchConfig(
            apiKey: "csk-live-secret-key-99887766",
            baseUrl: "https://api.cerebras.ai/v1",
            smallModel: "qwen-3.8-27b",
            largeModel: "gemma-4-31b"
        )

        let ownKeyDoc = try AgentDaemonManager.buildLaunchDocument(
            policyData: policyData,
            agentDir: agentDir,
            desktopPolicyPath: policyURL.path,
            directKey: directKey
        )
        let ownKeyModel = try XCTUnwrap(ownKeyDoc["model"] as? [String: Any])
        XCTAssertEqual(ownKeyModel["backend"] as? String, "own-key")
        XCTAssertEqual(ownKeyModel["ownKeyBaseUrl"] as? String, "https://api.cerebras.ai/v1")
        XCTAssertEqual(ownKeyModel["ownKeySmall"] as? String, "qwen-3.8-27b")
        XCTAssertEqual(ownKeyModel["ownKeyLarge"] as? String, "gemma-4-31b")

        let serializedDoc = String(
            data: try JSONSerialization.data(withJSONObject: ownKeyDoc),
            encoding: .utf8
        ) ?? ""
        XCTAssertFalse(
            serializedDoc.contains("csk-live-secret-key-99887766"),
            "LaunchDocument written to disk must NEVER contain the raw API key"
        )

        let ownKeyFrame = AgentDaemonManager.buildLaunchFrame(
            token: "bearer-loopback-token",
            epoch: 1,
            directKey: directKey
        )
        XCTAssertEqual(ownKeyFrame["version"] as? Int, 1)
        XCTAssertEqual(ownKeyFrame["token"] as? String, "bearer-loopback-token")
        XCTAssertEqual(ownKeyFrame["epoch"] as? Int, 1)
        let cred = try XCTUnwrap(ownKeyFrame["credential"] as? [String: Any])
        XCTAssertEqual(cred["version"] as? Int, 1)
        XCTAssertEqual(cred["value"] as? String, "csk-live-secret-key-99887766")

        let noneDoc = try AgentDaemonManager.buildLaunchDocument(
            policyData: policyData,
            agentDir: agentDir,
            desktopPolicyPath: policyURL.path,
            directKey: nil
        )
        let noneModel = try XCTUnwrap(noneDoc["model"] as? [String: Any])
        XCTAssertEqual(noneModel["backend"] as? String, "none")
        XCTAssertNil(noneModel["ownKeyBaseUrl"])

        let noneFrame = AgentDaemonManager.buildLaunchFrame(
            token: "bearer-loopback-token",
            epoch: 1,
            directKey: nil
        )
        XCTAssertNil(noneFrame["credential"])
    }

    func testBuildLaunchDocumentFiltersUnbundledActionsAgainstRealBundleManifest() throws {
        let agentDir = alphaRootURL().appendingPathComponent("apps/agent", isDirectory: true)
        let macPolicyURL = agentDir.appendingPathComponent("host/policy.macos.json")
        let basePolicyURL = agentDir.appendingPathComponent("host/policy.json")
        let manifestURL = agentDir.appendingPathComponent("dist/bundle/manifest.json")

        let macPolicyData = try Data(contentsOf: macPolicyURL)
        let basePolicyJson = try XCTUnwrap(
            try JSONSerialization.jsonObject(with: try Data(contentsOf: basePolicyURL)) as? [String: Any]
        )
        let baseAllowed = try XCTUnwrap(
            (basePolicyJson["actions"] as? [String: Any])?["allowed"] as? [String]
        )
        let manifestJson = try XCTUnwrap(
            try JSONSerialization.jsonObject(with: try Data(contentsOf: manifestURL)) as? [String: Any]
        )
        let manifestActions = Set(
            ((manifestJson["actions"] as? [[String: Any]]) ?? []).compactMap { $0["name"] as? String }
        )

        let launchDoc = try AgentDaemonManager.buildLaunchDocument(
            policyData: macPolicyData,
            agentDir: agentDir,
            desktopPolicyPath: macPolicyURL.path,
            directKey: nil
        )
        let policy = try XCTUnwrap(launchDoc["policy"] as? [String: Any])
        let actionsObj = try XCTUnwrap(policy["actions"] as? [String: Any])
        let emittedAllowed = try XCTUnwrap(actionsObj["allowed"] as? [String])
        let pluginsObj = try XCTUnwrap(policy["plugins"] as? [String: Any])
        let emittedPlugins = try XCTUnwrap(pluginsObj["load"] as? [String])

        XCTAssertFalse(emittedAllowed.isEmpty)
        XCTAssertEqual(Set(emittedAllowed).count, emittedAllowed.count, "actions.allowed must remain unique")

        // Every emitted allowed action must exist in the bundle manifest so agent-host never exits 78 (StaleAllowlist).
        let unbundledLeaks = emittedAllowed.filter { !manifestActions.contains($0) }
        XCTAssertEqual(unbundledLeaks, [], "Launch document leaked unbundled actions: \(unbundledLeaks)")

        let unbundledDesktopActions = [
            "COMPUTER_USE", "WINDOW", "CLIPBOARD", "COMPUTER_USE_AGENT",
            "READ", "WRITE", "EDIT", "FILE", "SHELL", "WORKTREE",
            "WEB_FETCH", "PTY_SESSION",
        ]
        for action in unbundledDesktopActions {
            XCTAssertFalse(emittedAllowed.contains(action), "Expected unbundled action \(action) to be filtered out")
        }

        // Unbundled desktop plugins are also filtered out.
        for plugin in ["@elizaos/plugin-computeruse", "@elizaos/plugin-coding-tools", "@elizaos/plugin-pty"] {
            XCTAssertFalse(emittedPlugins.contains(plugin), "Expected unbundled plugin \(plugin) to be filtered out")
        }

        // All bundled actions from base policy remain intact in original order, and refused CALCULATE is never added.
        XCTAssertEqual(emittedAllowed.filter { baseAllowed.contains($0) }, baseAllowed)
        XCTAssertFalse(emittedAllowed.contains("CALCULATE"))
        for expectedBundled in [
            "REPLY", "IGNORE", "NONE", "VIEWS",
            "NOTES_CREATE", "NOTES_LIST", "CLOCK_ALARM", "CLOCK_TIMER", "CLOCK_WORLD",
            "REMINDERS_MANAGE", "CALENDAR", "INBOX_READ", "INBOX_COMPOSE_EMAIL",
            "MAPS_PLACE", "BROWSER", "BROWSER_OPEN", "WORKFLOW", "WALLET",
            "DEVICE_CONTROL", "MEMORY_GRAPH", "SAFARI_COPILOT", "WEB_SEARCH",
        ] {
            XCTAssertTrue(emittedAllowed.contains(expectedBundled), "Expected bundled action \(expectedBundled) to be kept")
        }
    }

    func testBuildLaunchDocumentActionFilteringBuiltInsAndMissingManifestFallback() throws {
        let tempRoot = FileManager.default.temporaryDirectory
            .appendingPathComponent("alpha-manifest-filter-test-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempRoot, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempRoot) }

        let policyObj: [String: Any] = [
            "schema": 1,
            "actions": [
                "allowed": ["REPLY", "IGNORE", "VIEWS", "NOTES_CREATE", "COMPUTER_USE", "SHELL"],
                "refused": [:],
            ],
            "plugins": [
                "load": ["@elizaos/plugin-notes", "@elizaos/plugin-computeruse", "@elizaos/agent/views"],
                "product": "alpha-apps",
            ],
        ]
        let policyData = try JSONSerialization.data(withJSONObject: policyObj)

        // Case 1: Without dist/bundle/manifest.json, keep policy lists unfiltered.
        let fallbackDoc = try AgentDaemonManager.buildLaunchDocument(
            policyData: policyData,
            agentDir: tempRoot,
            directKey: nil
        )
        let fallbackPolicy = try XCTUnwrap(fallbackDoc["policy"] as? [String: Any])
        let fallbackAllowed = try XCTUnwrap((fallbackPolicy["actions"] as? [String: Any])?["allowed"] as? [String])
        let fallbackPlugins = try XCTUnwrap((fallbackPolicy["plugins"] as? [String: Any])?["load"] as? [String])
        XCTAssertEqual(fallbackAllowed, ["REPLY", "IGNORE", "VIEWS", "NOTES_CREATE", "COMPUTER_USE", "SHELL"])
        XCTAssertEqual(fallbackPlugins, ["@elizaos/plugin-notes", "@elizaos/plugin-computeruse", "@elizaos/agent/views"])

        // Case 2: With manifest.json listing bundled actions (omitting built-in REPLY/IGNORE/NONE),
        // keep listed actions + built-ins that were allowed by policy, drop unbundled actions, and do not inject NONE.
        let bundleDir = tempRoot.appendingPathComponent("dist/bundle", isDirectory: true)
        try FileManager.default.createDirectory(at: bundleDir, withIntermediateDirectories: true)
        let manifestObj: [String: Any] = [
            "schema": 1,
            "packages": [
                ["name": "@elizaos/plugin-notes"],
                ["name": "alpha-apps"],
            ],
            "actions": [
                ["name": "VIEWS"],
                ["name": "NOTES_CREATE"],
                ["name": "CALCULATE"],
            ],
        ]
        try JSONSerialization.data(withJSONObject: manifestObj)
            .write(to: bundleDir.appendingPathComponent("manifest.json"))

        let filteredDoc = try AgentDaemonManager.buildLaunchDocument(
            policyData: policyData,
            agentDir: tempRoot,
            directKey: nil
        )
        let filteredPolicy = try XCTUnwrap(filteredDoc["policy"] as? [String: Any])
        let filteredAllowed = try XCTUnwrap((filteredPolicy["actions"] as? [String: Any])?["allowed"] as? [String])
        let filteredPlugins = try XCTUnwrap((filteredPolicy["plugins"] as? [String: Any])?["load"] as? [String])

        XCTAssertEqual(filteredAllowed, ["REPLY", "IGNORE", "VIEWS", "NOTES_CREATE"])
        XCTAssertFalse(filteredAllowed.contains("NONE"), "Built-in actions absent from policy must not be injected")
        XCTAssertFalse(filteredAllowed.contains("CALCULATE"), "Manifest actions absent from policy must not be injected")
        XCTAssertEqual(filteredPlugins, ["@elizaos/plugin-notes", "@elizaos/agent/views"])
    }

    @MainActor
    func testOverlappingRestartsOfASlowAgentLeaveOneHealthyAgent() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("alpha-daemon-restart-test-\(UUID().uuidString)", isDirectory: true)
        let bundleDir = root.appendingPathComponent("agent/dist/bundle", isDirectory: true)
        try FileManager.default.createDirectory(at: bundleDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let agentDir = root.appendingPathComponent("agent", isDirectory: true)
        let policyURL = root.appendingPathComponent("policy.json")
        let pidsURL = root.appendingPathComponent("pids")
        try "{}".write(to: agentDir.appendingPathComponent("package.json"), atomically: true, encoding: .utf8)
        try #"{"actions":{"allowed":["REPLY"]},"plugins":{"load":[]}}"#.write(to: policyURL, atomically: true, encoding: .utf8)
        try """
        import { appendFileSync } from "node:fs";
        import { createServer } from "node:http";
        appendFileSync(\(String(reflecting: pidsURL.path)), `${process.pid}\\n`);
        process.on("SIGTERM", () => {});
        const [host, port] = process.argv.at(-1).split(":");
        createServer((_, response) => response.end('{"ready":true}')).listen(Number(port), host);
        """.write(to: bundleDir.appendingPathComponent("agent.mjs"), atomically: true, encoding: .utf8)

        let probe = MockLoopbackBackend(expectedUpstreamToken: "")
        let port = try await probe.start()
        probe.stop()
        let daemon = AgentDaemonManager(configuration: AgentDaemonConfiguration(
            port: port,
            agentDirectory: agentDir,
            policyPath: policyURL,
            stateDirectory: root.appendingPathComponent("state", isDirectory: true),
            directKeyConfigFile: root.appendingPathComponent("no-direct-key.json"),
            useKeychainForDirectKey: false
        ))
        defer { daemon.stopSynchronouslyForTermination() }
        func settle() async throws {
            let deadline = Date().addingTimeInterval(60)
            while daemon.state == .starting && Date() < deadline {
                try await Task.sleep(nanoseconds: 50_000_000)
            }
            XCTAssertEqual(daemon.state, .running)
        }
        func liveAgents() throws -> Int {
            try String(contentsOf: pidsURL, encoding: .utf8).split(separator: "\n").compactMap { Int32($0) }.filter { kill($0, 0) == 0 }.count
        }

        daemon.start()
        try await settle()
        async let first: Void = daemon.restart()
        try await Task.sleep(nanoseconds: 200_000_000)
        async let second: Void = daemon.restart()
        _ = await (first, second)
        try await settle()
        XCTAssertEqual(try liveAgents(), 1)

        await daemon.stop()
        XCTAssertEqual(try liveAgents(), 0)
    }

    func testEnsurePrivateStateDirectoryCreatesAndTightensPermissionsTo0700() throws {
        let fm = FileManager.default
        let tempRoot = fm.temporaryDirectory
            .appendingPathComponent("alpha-private-state-test-\(UUID().uuidString)", isDirectory: true)
        defer { try? fm.removeItem(at: tempRoot) }

        let newStateDir = tempRoot.appendingPathComponent("nested/agent-state", isDirectory: true)
        try AgentDaemonManager.ensurePrivateStateDirectory(newStateDir)

        let createdAttrs = try fm.attributesOfItem(atPath: newStateDir.path)
        let createdMode = (createdAttrs[.posixPermissions] as? NSNumber)?.intValue ?? -1
        XCTAssertEqual(createdMode & 0o777, 0o700, "New state directory must be mode 0700")

        // Simulate a state directory left at 0755 and verify it is tightened back to 0700.
        try fm.setAttributes([.posixPermissions: 0o755], ofItemAtPath: newStateDir.path)
        let loosenedMode = ((try fm.attributesOfItem(atPath: newStateDir.path)[.posixPermissions] as? NSNumber)?.intValue ?? 0) & 0o777
        XCTAssertEqual(loosenedMode, 0o755)

        try AgentDaemonManager.ensurePrivateStateDirectory(newStateDir)
        let tightenedMode = ((try fm.attributesOfItem(atPath: newStateDir.path)[.posixPermissions] as? NSNumber)?.intValue ?? 0) & 0o777
        XCTAssertEqual(tightenedMode, 0o700, "Existing state directory must be tightened to 0700")
    }
}
