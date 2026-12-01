import Foundation

/// Lightweight `WKUserScript` generator exposing desktop bridge metadata to the unmodified
/// `alpha/apps/app/dist/` web application running inside `AlphaMac`.
public enum DesktopBridgeScript {
    public struct HostContext: Sendable {
        public let agentOriginPath: String
        public let loopbackAgentURL: String
        public let pairingURL: String
        public let hostName: String
        public let accessibilityGranted: Bool
        public let screenRecordingGranted: Bool
        public let version: String

        public init(
            agentOriginPath: String = "/agent",
            loopbackAgentURL: String,
            pairingURL: String,
            hostName: String,
            accessibilityGranted: Bool,
            screenRecordingGranted: Bool,
            version: String = "0.1.0"
        ) {
            self.agentOriginPath = agentOriginPath
            self.loopbackAgentURL = loopbackAgentURL
            self.pairingURL = pairingURL
            self.hostName = hostName
            self.accessibilityGranted = accessibilityGranted
            self.screenRecordingGranted = screenRecordingGranted
            self.version = version
        }
    }

    /// Generates a lightweight JS shim injected at `.atDocumentStart`.
    /// Intentionally keeps `window.Capacitor` untouched so `alpha/apps/app/dist/` uses
    /// `browserPlatform(location.origin)` over `DistSchemeHandler`'s same-origin `/agent/*` proxy.
    public static func makeBootstrapScript(context: HostContext) -> String {
        let payload: [String: Any] = [
            "platform": "macos",
            "isMacHost": true,
            "version": context.version,
            "hostName": context.hostName,
            "agentPath": context.agentOriginPath,
            "loopbackAgentURL": context.loopbackAgentURL,
            "pairingURL": context.pairingURL,
            "permissions": [
                "accessibility": context.accessibilityGranted,
                "screenRecording": context.screenRecordingGranted,
            ],
        ]

        let jsonLiteral: String
        if let data = try? JSONSerialization.data(withJSONObject: payload, options: [.sortedKeys]),
           let str = String(data: data, encoding: .utf8) {
            jsonLiteral = str
                .replacingOccurrences(of: "\u{2028}", with: "\\u2028")
                .replacingOccurrences(of: "\u{2029}", with: "\\u2029")
        } else {
            jsonLiteral = #"{"platform":"macos","isMacHost":true}"#
        }

        return """
        (function() {
          const info = \(jsonLiteral);
          const post = function(action, detail) {
            try {
              const handler = window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.alphaMac;
              if (handler) handler.postMessage({ action: action, detail: detail || {} });
            } catch (_e) {}
          };
          window.__ALPHA_MAC__ = Object.assign({}, info, {
            openPairingSheet: function() { post('openPairingSheet'); },
            openPermissions: function() { post('openPermissions'); },
            toggleFloatingPill: function() { post('toggleFloatingPill'); },
            copyText: function(text) { post('copyText', { text: String(text || '') }); }
          });
          document.documentElement.dataset.alphaHost = 'macos';
        })();
        """
    }
}
