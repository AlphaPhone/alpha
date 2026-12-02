import Foundation
import XCTest

final class PolicyMacOSTests: XCTestCase {

    private struct AgentPolicy: Decodable {
        struct Actions: Decodable {
            let allowed: [String]
            let refused: [String: String]
        }
        struct Plugins: Decodable {
            let load: [String]
            let product: String?
        }
        let schema: Int
        let actions: Actions
        let plugins: Plugins
    }

    private func alphaRootURL() -> URL {
        // Tests live at: <alpha>/apps/app/macos/Tests/AlphaMacCoreTests/PolicyMacOSTests.swift
        let fileURL = URL(fileURLWithPath: #filePath)
        return fileURL
            .deletingLastPathComponent() // AlphaMacCoreTests
            .deletingLastPathComponent() // Tests
            .deletingLastPathComponent() // macos
            .deletingLastPathComponent() // app
            .deletingLastPathComponent() // apps
            .deletingLastPathComponent() // alpha
    }

    func testPolicyMacOSMatchesSchemaAndEnablesDesktopComputerUse() throws {
        let hostDir = alphaRootURL().appendingPathComponent("apps/agent/host", isDirectory: true)
        let baseURL = hostDir.appendingPathComponent("policy.json")
        let macURL = hostDir.appendingPathComponent("policy.macos.json")

        let baseData = try Data(contentsOf: baseURL)
        let macData = try Data(contentsOf: macURL)

        let decoder = JSONDecoder()
        let basePolicy = try decoder.decode(AgentPolicy.self, from: baseData)
        let macPolicy = try decoder.decode(AgentPolicy.self, from: macData)

        // Exact schema constraints matching eliza/packages/agent/src/host/launch.schema.vibe
        XCTAssertEqual(macPolicy.schema, 1)
        XCTAssertFalse(macPolicy.actions.allowed.isEmpty)
        XCTAssertEqual(Set(macPolicy.actions.allowed).count, macPolicy.actions.allowed.count, "actions.allowed must have unique names")
        XCTAssertEqual(Set(macPolicy.plugins.load).count, macPolicy.plugins.load.count, "plugins.load must have unique names")
        XCTAssertEqual(macPolicy.plugins.product, "alpha-apps")
        if let product = macPolicy.plugins.product {
            XCTAssertFalse(macPolicy.plugins.load.contains(product), "plugins.product must not be duplicated in plugins.load")
        }

        // Preserve all base Alpha actions & plugins.
        let macActions = Set(macPolicy.actions.allowed)
        for action in basePolicy.actions.allowed {
            XCTAssertTrue(macActions.contains(action), "policy.macos.json missing base action \(action)")
        }
        let macPlugins = Set(macPolicy.plugins.load)
        for plugin in basePolicy.plugins.load {
            XCTAssertTrue(macPlugins.contains(plugin), "policy.macos.json missing base plugin \(plugin)")
        }

        // Desktop Computer Use + local terminal/coding tools enabled.
        XCTAssertTrue(macPlugins.contains("@elizaos/plugin-computeruse"))
        XCTAssertTrue(macPlugins.contains("@elizaos/plugin-coding-tools"))
        XCTAssertTrue(macPlugins.contains("@elizaos/plugin-pty"))

        for requiredDesktopAction in ["COMPUTER_USE", "WINDOW", "CLIPBOARD", "COMPUTER_USE_AGENT", "READ", "WRITE", "EDIT", "FILE", "SHELL", "PTY_SESSION"] {
            XCTAssertTrue(macActions.contains(requiredDesktopAction), "policy.macos.json missing desktop action \(requiredDesktopAction)")
        }
    }
}
