import Foundation
import XCTest
@testable import AlphaMacCore

final class AgentDaemonDirectKeyTests: XCTestCase {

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
}
