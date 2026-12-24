import AlphaMacCore
import AppKit
import Combine
import Foundation
import SwiftUI

/// Central desktop state owning the supervised agent daemon, macOS permissions,
/// authenticated LAN/Tailscale pairing proxy, `⌥Space` global hotkey, and floating Ask Alpha pill.
@MainActor
public final class AlphaMacController: ObservableObject {
    public let daemon: AgentDaemonManager
    public let permissions: MacPermissionsManager
    public let pairingProxy: PairingProxyServer

    @Published public var showPairingSheet = false
    @Published public var showPermissionsPopover = false
    @Published public var showLogsPopover = false
    @Published public private(set) var proxyRunning = false
    @Published public private(set) var proxyPort: UInt16 = PairingProxyServer.defaultPort
    @Published public private(set) var proxyError: String?
    @Published public private(set) var pairingPayload: PairingPayload
    @Published public private(set) var detectedAddress: DetectedHostAddress
    @Published public private(set) var qrImage: NSImage?
    @Published public private(set) var distRoot: URL?
    @Published public private(set) var isPillVisible = false

    /// Opens a new main window for the pill; set by the first one, which also creates the pill, and still used after that window has closed.
    var openMainWindow: (() -> Void)?

    private var hotKeyManager: GlobalHotKeyManager?
    private var pillController: FloatingAskPillController?
    private var cancellables = Set<AnyCancellable>()
    private var didBootstrap = false
    private var proxyStarting = false

    public init() {
        let daemonPort = UInt16(ProcessInfo.processInfo.environment["ALPHA_AGENT_PORT"] ?? "") ?? 18420
        let proxyPortEnv = UInt16(ProcessInfo.processInfo.environment["ALPHA_PROXY_PORT"] ?? "") ?? PairingProxyServer.defaultPort

        let daemon = AgentDaemonManager(configuration: AgentDaemonConfiguration(port: daemonPort))
        let permissions = MacPermissionsManager()
        let proxy = PairingProxyServer(
            listenPort: proxyPortEnv,
            upstreamPort: daemonPort,
            upstreamBearerToken: daemon.internalBearerToken
        )

        let initial = proxy.currentPairingPayload()

        self.daemon = daemon
        self.permissions = permissions
        self.pairingProxy = proxy
        self.proxyPort = proxyPortEnv
        self.pairingPayload = initial.payload
        self.detectedAddress = initial.detected
        self.qrImage = initial.payload.toURLString().flatMap { QRCodeGenerator.generateNSImage(from: $0, scale: 10) }
        self.distRoot = Self.resolveDistRoot()

        // Forward nested ObservableObject changes so MenuBarExtra & Toolbar stay live.
        daemon.objectWillChange
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)
        permissions.objectWillChange
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)
    }

    /// Boot the daemon and register the global `⌥Space` hotkey once. The LAN/Tailscale pairing proxy is not
    /// started here: its bearer token is generated for this launch and only shown in the pairing sheet, so no
    /// phone can use the proxy before the owner opens that sheet, which starts it.
    public func bootstrapIfNeeded() {
        guard !didBootstrap else { return }
        didBootstrap = true

        daemon.start()
        pairingProxy.upstreamBearerToken = daemon.internalBearerToken

        let pill = FloatingAskPillController(
            daemon: daemon,
            onOpenMainWindow: { [weak self] in
                self?.activateMainWindow { self?.openMainWindow?() }
            },
            onVisibilityChange: { [weak self] visible in
                self?.isPillVisible = visible
            }
        )
        self.pillController = pill

        self.hotKeyManager = GlobalHotKeyManager { [weak self] in
            Task { @MainActor [weak self] in
                self?.toggleFloatingPill()
            }
        }
    }

    /// Start listening for a paired phone, once; opening the pairing sheet calls it, and calls it again after a failure.
    public func startPairingProxy() {
        guard !proxyRunning, !proxyStarting else { return }
        proxyStarting = true
        Task { [weak self] in
            guard let self else { return }
            defer { self.proxyStarting = false }
            do {
                let boundPort = try await self.pairingProxy.start()
                self.proxyPort = boundPort
                self.proxyRunning = true
                self.proxyError = nil
                self.refreshPairingInfo()
            } catch {
                self.proxyRunning = false
                self.proxyError = error.localizedDescription
            }
        }
    }

    public func refreshPairingInfo() {
        let info = pairingProxy.currentPairingPayload()
        pairingPayload = info.payload
        detectedAddress = info.detected
        qrImage = info.payload.toURLString().flatMap { QRCodeGenerator.generateNSImage(from: $0, scale: 10) }
    }

    public func rotatePairingToken() {
        pairingProxy.rotateToken()
        refreshPairingInfo()
    }

    public func restartDaemon() {
        Task { [weak self] in
            guard let self else { return }
            await self.daemon.restart()
            self.pairingProxy.upstreamBearerToken = self.daemon.internalBearerToken
        }
    }

    public func toggleFloatingPill() {
        pillController?.toggle()
    }

    public func showFloatingPill() {
        pillController?.show()
    }

    public func hideFloatingPill() {
        pillController?.hide()
    }

    public func activateMainWindow(orOpen openWindow: () -> Void) {
        NSApp.activate(ignoringOtherApps: true)
        if let mainWindow = NSApp.windows.first(where: { !($0 is NSPanel) && ($0.canBecomeMain || $0.isMiniaturized) }) {
            mainWindow.makeKeyAndOrderFront(nil)
        } else {
            openWindow()
        }
    }

    public func reloadDistRoot() {
        distRoot = Self.resolveDistRoot()
    }

    public func shutdownForTermination() {
        hotKeyManager?.unregister()
        hotKeyManager = nil
        pairingProxy.stop()
        daemon.stopSynchronouslyForTermination()
    }

    public func makeDesktopBridgeContext() -> DesktopBridgeScript.HostContext {
        DesktopBridgeScript.HostContext(
            loopbackAgentURL: daemon.loopbackBaseURL.absoluteString,
            hostName: pairingPayload.name,
            accessibilityGranted: permissions.accessibilityGranted,
            screenRecordingGranted: permissions.screenRecordingGranted
        )
    }

    /// Locate `alpha/apps/app/dist/` either inside `AlphaMac.app/Contents/Resources/dist/`
    /// or by walking upward from the SwiftPM build / working directory.
    public static func resolveDistRoot() -> URL? {
        let fm = FileManager.default
        var candidates: [URL] = []

        if let envDist = ProcessInfo.processInfo.environment["ALPHA_DIST_DIR"], !envDist.isEmpty {
            candidates.append(URL(fileURLWithPath: envDist, isDirectory: true))
        }
        if let bundledDist = Bundle.main.resourceURL?.appendingPathComponent("dist", isDirectory: true) {
            candidates.append(bundledDist)
        }

        let roots = [
            URL(fileURLWithPath: fm.currentDirectoryPath, isDirectory: true),
            Bundle.main.bundleURL.deletingLastPathComponent(),
            URL(fileURLWithPath: CommandLine.arguments.first ?? "", isDirectory: false).deletingLastPathComponent(),
        ]
        for start in roots {
            var cursor = start.standardizedFileURL
            for _ in 0..<8 {
                candidates.append(cursor.appendingPathComponent("dist", isDirectory: true))
                candidates.append(cursor.appendingPathComponent("apps/app/dist", isDirectory: true))
                let parent = cursor.deletingLastPathComponent()
                if parent.path == cursor.path { break }
                cursor = parent
            }
        }

        for dir in candidates {
            let indexFile = dir.appendingPathComponent("index.html")
            if fm.fileExists(atPath: indexFile.path) {
                return dir.standardizedFileURL
            }
        }
        return nil
    }
}
