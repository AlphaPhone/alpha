import SwiftUI
import WebKit
import ElizaMemoryGraphCore
import ElizaPhotoGraphCore
import ElizaSafariExtensionCore
import ElizaLocalVoice

@MainActor
final class AlphaAppearanceStore: ObservableObject {
    @Published var isDark: Bool? = nil

    var colorScheme: ColorScheme? {
        guard let isDark else { return nil }
        return isDark ? .dark : .light
    }

    var backdropColor: Color {
        guard let isDark else { return Color(uiColor: .systemBackground) }
        return isDark ? Color.black : Color.white
    }
}

@main
struct AlphaPhoneIOSApp: App {
    private let demoSeed: Bool
    @StateObject private var appearance = AlphaAppearanceStore()

    init() {
        let isDemoSeed = CommandLine.arguments.contains("--demo-seed")
        self.demoSeed = isDemoSeed
        PlaceGeofenceEngine.shared.registerBackgroundTask()
        PlaceGeofenceEngine.shared.scheduleOvernightScan()
        Task {
            _ = await ElizaLocalVoiceManager.shared.bootstrapIfInstalled()
        }
        if isDemoSeed {
            Task {
                _ = try? await ScreenshotScanner.shared.runLiveVisionOCRSamplePack()
                await SafariNativeMessageRouter.seedSampleSafariMemories()
                await MainActor.run {
                    NotificationCenter.default.post(name: .elizaMemoryGraphDidChange, object: nil)
                }
            }
        }
    }

    var body: some Scene {
        WindowGroup {
            ZStack {
                appearance.backdropColor
                    .ignoresSafeArea()
                AlphaWebViewContainer(demoSeed: demoSeed, appearance: appearance)
                    .ignoresSafeArea(.container, edges: [.bottom])
            }
            .preferredColorScheme(appearance.colorScheme)
            .tint(ElizaTheme.accent)
        }
    }
}

private struct AlphaWebViewContainer: UIViewRepresentable {
    let demoSeed: Bool
    let appearance: AlphaAppearanceStore

    func makeCoordinator() -> AlphaCapacitorBridge {
        AlphaCapacitorBridge(appearance: appearance)
    }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true

        if let distRoot = Bundle.main.resourceURL?.appendingPathComponent("public", isDirectory: true),
           FileManager.default.fileExists(atPath: distRoot.path) {
            config.setURLSchemeHandler(AlphaDistSchemeHandler(distRoot: distRoot), forURLScheme: "capacitor")
        }

        let userContent = WKUserContentController()
        let script = WKUserScript(
            source: AlphaCapacitorBridge.bootstrapScript(demoSeed: demoSeed),
            injectionTime: .atDocumentStart,
            forMainFrameOnly: false
        )
        userContent.addUserScript(script)
        userContent.add(context.coordinator, name: "bridge")
        config.userContentController = userContent

        let webView = WKWebView(frame: .zero, configuration: config)
        webView.navigationDelegate = context.coordinator
        webView.uiDelegate = context.coordinator
        webView.scrollView.delegate = context.coordinator
        webView.scrollView.contentInsetAdjustmentBehavior = .never
        webView.scrollView.isScrollEnabled = false
        webView.scrollView.bounces = false
        webView.scrollView.bouncesZoom = false
        webView.scrollView.minimumZoomScale = 1.0
        webView.scrollView.maximumZoomScale = 1.0
        webView.scrollView.zoomScale = 1.0
        webView.scrollView.pinchGestureRecognizer?.isEnabled = false
        webView.isOpaque = false
        webView.backgroundColor = .clear
        webView.scrollView.backgroundColor = .clear
        context.coordinator.attach(webView: webView)

        if let url = URL(string: "capacitor://localhost/") {
            webView.load(URLRequest(url: url))
        }
        return webView
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}
}
