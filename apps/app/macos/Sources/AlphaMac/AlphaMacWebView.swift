import AlphaMacCore
import AppKit
import SwiftUI
import WebKit

/// Thin native macOS `WKWebView` wrapper loading the exact same `alpha/apps/app/dist/`
/// React/Vite bundle via `DistSchemeHandler` (`alpha://localhost/`) with a lightweight
/// desktop bridge `WKUserScript` shim.
struct AlphaMacWebView: NSViewRepresentable {
    @ObservedObject var controller: AlphaMacController
    let distRoot: URL

    func makeCoordinator() -> Coordinator {
        Coordinator(controller: controller)
    }

    func makeNSView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        config.preferences.setValue(true, forKey: "developerExtrasEnabled")

        let schemeHandler = DistSchemeHandler(distRoot: distRoot) { [weak controller] in
            controller?.daemon.localUpstream
        }
        config.setURLSchemeHandler(schemeHandler, forURLScheme: DistSchemeHandler.scheme)
        context.coordinator.schemeHandler = schemeHandler

        let userContent = WKUserContentController()
        let bootstrapJS = DesktopBridgeScript.makeBootstrapScript(context: controller.makeDesktopBridgeContext())
        let script = WKUserScript(
            source: bootstrapJS,
            injectionTime: .atDocumentStart,
            forMainFrameOnly: false
        )
        userContent.addUserScript(script)
        userContent.add(context.coordinator, name: "alphaMac")
        config.userContentController = userContent

        let webView = WKWebView(frame: .zero, configuration: config)
        webView.navigationDelegate = context.coordinator
        webView.uiDelegate = context.coordinator
        webView.allowsBackForwardNavigationGestures = true
        if #available(macOS 13.3, *) {
            webView.isInspectable = true
        }
        context.coordinator.webView = webView

        webView.load(URLRequest(url: DistSchemeHandler.entryURL))
        return webView
    }

    func updateNSView(_ nsView: WKWebView, context: Context) {
        // Keep desktop host metadata synced when permissions or pairing URL update.
        let permsA = controller.permissions.accessibilityGranted ? "true" : "false"
        let permsS = controller.permissions.screenRecordingGranted ? "true" : "false"
        let js = """
        if (window.__ALPHA_MAC__) {
          window.__ALPHA_MAC__.permissions = { accessibility: \(permsA), screenRecording: \(permsS) };
        }
        """
        nsView.evaluateJavaScript(js, completionHandler: nil)
    }

    @MainActor
    final class Coordinator: NSObject, WKScriptMessageHandler, WKNavigationDelegate, WKUIDelegate {
        let controller: AlphaMacController
        var schemeHandler: DistSchemeHandler?
        weak var webView: WKWebView?

        init(controller: AlphaMacController) {
            self.controller = controller
            super.init()
        }

        func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
            guard message.name == "alphaMac",
                  let body = message.body as? [String: Any],
                  let action = body["action"] as? String else {
                return
            }

            switch action {
            case "openPairingSheet":
                controller.refreshPairingInfo()
                controller.showPairingSheet = true
            case "openPermissions":
                controller.permissions.refresh()
                controller.showPermissionsPopover = true
            case "toggleFloatingPill":
                controller.toggleFloatingPill()
            case "copyText":
                if let detail = body["detail"] as? [String: Any],
                   let text = detail["text"] as? String {
                    let pasteboard = NSPasteboard.general
                    pasteboard.clearContents()
                    pasteboard.setString(text, forType: .string)
                }
            default:
                break
            }
        }

        func webView(
            _ webView: WKWebView,
            decidePolicyFor navigationAction: WKNavigationAction,
            decisionHandler: @escaping (WKNavigationActionPolicy) -> Void
        ) {
            guard let url = navigationAction.request.url else {
                decisionHandler(.allow)
                return
            }
            if url.scheme == DistSchemeHandler.scheme || url.scheme == "about" || url.scheme == "blob" || url.scheme == "data" {
                decisionHandler(.allow)
                return
            }
            if navigationAction.navigationType == .linkActivated,
               let scheme = url.scheme?.lowercased(),
               scheme == "http" || scheme == "https" || scheme == "mailto" {
                NSWorkspace.shared.open(url)
                decisionHandler(.cancel)
                return
            }
            decisionHandler(.allow)
        }

        func webView(
            _ webView: WKWebView,
            createWebViewWith configuration: WKWebViewConfiguration,
            for navigationAction: WKNavigationAction,
            windowFeatures: WKWindowFeatures
        ) -> WKWebView? {
            if let url = navigationAction.request.url {
                NSWorkspace.shared.open(url)
            }
            return nil
        }

        func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
            webView.reload()
        }
    }
}
