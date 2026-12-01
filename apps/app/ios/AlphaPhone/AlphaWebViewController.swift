import AVFoundation
import Foundation
import OSLog
import Photos
import PhotosUI
import SafariServices
import UIKit
import UniformTypeIdentifiers
import UserNotifications
import WebKit
import ElizaMemoryGraphCore
import ElizaPhotoGraphCore
import ElizaSafariExtensionCore
import ElizaOSBridges

private let webViewLogger = Logger(subsystem: "ai.alphacompute.alphaphone", category: "WebView")

@MainActor
private final class AlphaPhotoPickerCoordinator: NSObject, PHPickerViewControllerDelegate, UIAdaptivePresentationControllerDelegate {
    private var continuation: CheckedContinuation<[PHPickerResult], Never>?
    private var retainedSelf: AlphaPhotoPickerCoordinator?

    private func finish(with results: [PHPickerResult]) {
        guard let cont = continuation else { return }
        continuation = nil
        retainedSelf = nil
        cont.resume(returning: results)
    }

    func present(limit: Int) async -> [PHPickerResult] {
        guard let presenter = PhotoLibraryAccessHelper.topMostViewController() else {
            return []
        }
        return await withCheckedContinuation { cont in
            self.continuation = cont
            self.retainedSelf = self
            var config = PHPickerConfiguration(photoLibrary: .shared())
            config.filter = .images
            config.selectionLimit = limit <= 0 ? 0 : limit
            config.preferredAssetRepresentationMode = .current
            let picker = PHPickerViewController(configuration: config)
            picker.delegate = self
            picker.presentationController?.delegate = self
            presenter.present(picker, animated: true)
        }
    }

    func picker(_ picker: PHPickerViewController, didFinishPicking results: [PHPickerResult]) {
        picker.dismiss(animated: true)
        finish(with: results)
    }

    func presentationControllerDidDismiss(_ presentationController: UIPresentationController) {
        finish(with: [])
    }

    static func loadPickedInput(from result: PHPickerResult) async -> PickedPhotoInput? {
        let provider = result.itemProvider
        guard provider.hasItemConformingToTypeIdentifier(UTType.image.identifier) else { return nil }
        let data: Data? = await withCheckedContinuation { dataCont in
            provider.loadDataRepresentation(forTypeIdentifier: UTType.image.identifier) { rawData, _ in
                dataCont.resume(returning: rawData)
            }
        }
        guard let data, !data.isEmpty else { return nil }
        var capturedAt: Date?
        var lat: Double?
        var lon: Double?
        var isScreenshot = false
        if let assetId = result.assetIdentifier, !assetId.isEmpty {
            let fetch = PHAsset.fetchAssets(withLocalIdentifiers: [assetId], options: nil)
            if let asset = fetch.firstObject {
                capturedAt = asset.creationDate
                lat = asset.location?.coordinate.latitude
                lon = asset.location?.coordinate.longitude
                isScreenshot = asset.mediaSubtypes.contains(.photoScreenshot)
            }
        }
        return PickedPhotoInput(
            id: result.assetIdentifier,
            imageData: data,
            capturedAt: capturedAt,
            latitude: lat,
            longitude: lon,
            isScreenshot: isScreenshot
        )
    }
}

@MainActor
final class AlphaDistSchemeHandler: NSObject, WKURLSchemeHandler {
    private let distRoot: URL
    private var stoppedTasks = Set<ObjectIdentifier>()
    private var activeTasks: [ObjectIdentifier: Task<Void, Never>] = [:]

    init(distRoot: URL) {
        self.distRoot = distRoot.standardizedFileURL
    }

    func webView(_ webView: WKWebView, start urlSchemeTask: WKURLSchemeTask) {
        let taskKey = ObjectIdentifier(urlSchemeTask)
        stoppedTasks.remove(taskKey)

        guard let url = urlSchemeTask.request.url else {
            if !stoppedTasks.contains(taskKey) {
                urlSchemeTask.didFailWithError(URLError(.badURL))
            }
            return
        }

        if url.path == "/__eliza_asset" {
            serveElizaAsset(url: url, urlSchemeTask: urlSchemeTask, taskKey: taskKey)
            return
        }

        var relPath = url.path
        if relPath.isEmpty || relPath == "/" {
            relPath = "/index.html"
        }

        let trimmed = String(relPath.dropFirst())
        let candidate = distRoot.appendingPathComponent(trimmed).standardizedFileURL
        let insideRoot = candidate.path == distRoot.path || candidate.path.hasPrefix(distRoot.path + "/")
        let resolved: URL
        if insideRoot,
           FileManager.default.fileExists(atPath: candidate.path),
           !candidate.hasDirectoryPath {
            resolved = candidate
        } else if URL(fileURLWithPath: trimmed).pathExtension.isEmpty {
            resolved = distRoot.appendingPathComponent("index.html")
        } else {
            if !stoppedTasks.contains(taskKey) {
                respondNotFound(url: url, urlSchemeTask: urlSchemeTask)
            }
            return
        }

        guard let data = try? Data(contentsOf: resolved) else {
            if !stoppedTasks.contains(taskKey) {
                urlSchemeTask.didFailWithError(URLError(.fileDoesNotExist))
            }
            return
        }

        guard !stoppedTasks.contains(taskKey) else { return }
        let mime = Self.mimeType(for: resolved.pathExtension.lowercased())
        let response = HTTPURLResponse(
            url: url,
            statusCode: 200,
            httpVersion: "HTTP/1.1",
            headerFields: [
                "Content-Type": mime,
                "Content-Length": "\(data.count)",
                "Access-Control-Allow-Origin": "*",
                "Cache-Control": "no-cache",
            ]
        )!
        urlSchemeTask.didReceive(response)
        urlSchemeTask.didReceive(data)
        urlSchemeTask.didFinish()
    }

    func webView(_ webView: WKWebView, stop urlSchemeTask: WKURLSchemeTask) {
        let taskKey = ObjectIdentifier(urlSchemeTask)
        stoppedTasks.insert(taskKey)
        activeTasks.removeValue(forKey: taskKey)?.cancel()
    }

    private func serveElizaAsset(url: URL, urlSchemeTask: WKURLSchemeTask, taskKey: ObjectIdentifier) {
        let queryItems = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        let assetId = queryItems.first(where: { $0.name == "id" })?.value?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !assetId.isEmpty else {
            if !stoppedTasks.contains(taskKey) {
                respondNotFound(url: url, urlSchemeTask: urlSchemeTask)
            }
            return
        }
        let requestedSize = Int(queryItems.first(where: { $0.name == "size" })?.value ?? "") ?? 320
        let maxDimension = CGFloat(min(max(requestedSize, 64), 2048))

        let task = Task { [weak self] in
            let jpegData = await AssetImageCache.shared.jpegData(forAssetId: assetId, maxDimension: maxDimension)
            await MainActor.run {
                guard let self else { return }
                self.activeTasks.removeValue(forKey: taskKey)
                guard !self.stoppedTasks.contains(taskKey) else {
                    self.stoppedTasks.remove(taskKey)
                    return
                }
                guard let data = jpegData, !data.isEmpty else {
                    self.respondNotFound(url: url, urlSchemeTask: urlSchemeTask)
                    return
                }
                let response = HTTPURLResponse(
                    url: url,
                    statusCode: 200,
                    httpVersion: "HTTP/1.1",
                    headerFields: [
                        "Content-Type": "image/jpeg",
                        "Content-Length": "\(data.count)",
                        "Access-Control-Allow-Origin": "*",
                        "Cache-Control": "private, max-age=3600",
                    ]
                )!
                urlSchemeTask.didReceive(response)
                urlSchemeTask.didReceive(data)
                urlSchemeTask.didFinish()
            }
        }
        activeTasks[taskKey] = task
    }

    private func respondNotFound(url: URL, urlSchemeTask: WKURLSchemeTask) {
        let notFound = HTTPURLResponse(
            url: url,
            statusCode: 404,
            httpVersion: "HTTP/1.1",
            headerFields: [
                "Content-Type": "text/plain; charset=utf-8",
                "Content-Length": "9",
                "Access-Control-Allow-Origin": "*",
                "Cache-Control": "no-store",
            ]
        )!
        urlSchemeTask.didReceive(notFound)
        urlSchemeTask.didReceive(Data("Not Found".utf8))
        urlSchemeTask.didFinish()
    }

    private static func mimeType(for ext: String) -> String {
        switch ext {
        case "html": return "text/html; charset=utf-8"
        case "js", "mjs": return "application/javascript; charset=utf-8"
        case "css": return "text/css; charset=utf-8"
        case "json": return "application/json; charset=utf-8"
        case "txt": return "text/plain; charset=utf-8"
        case "svg": return "image/svg+xml"
        case "png": return "image/png"
        case "jpg", "jpeg": return "image/jpeg"
        case "webp": return "image/webp"
        case "wasm": return "application/wasm"
        case "woff2": return "font/woff2"
        case "woff": return "font/woff"
        case "ttf": return "font/ttf"
        case "otf": return "font/otf"
        case "gz": return "application/gzip"
        case "ico": return "image/x-icon"
        default: return "application/octet-stream"
        }
    }
}

@MainActor
final class AlphaCapacitorBridge: NSObject, WKScriptMessageHandler, WKNavigationDelegate, UIScrollViewDelegate {
    weak var webView: WKWebView?
    private weak var appearance: AlphaAppearanceStore?

    init(appearance: AlphaAppearanceStore? = nil) {
        self.appearance = appearance
        super.init()
    }

    deinit {
        NotificationCenter.default.removeObserver(self)
    }

    func attach(webView: WKWebView) {
        self.webView = webView
        NotificationCenter.default.removeObserver(self)
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleKeyboardWillShow),
            name: UIResponder.keyboardWillShowNotification,
            object: nil
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleKeyboardWillHide),
            name: UIResponder.keyboardWillHideNotification,
            object: nil
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleMemoryGraphDidChange),
            name: .elizaMemoryGraphDidChange,
            object: nil
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handlePhotoLibraryOrForegroundChange),
            name: .elizaPhotoLibraryDidChange,
            object: nil
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handlePhotoLibraryOrForegroundChange),
            name: UIApplication.willEnterForegroundNotification,
            object: nil
        )
        PhotoLibraryChangeRelay.shared.ensureRegistered()
        OnDeviceVoiceEngine.shared.onEvent = { [weak self] eventName, payload in
            self?.emitEvent(plugin: "AlphaVoiceCloud", event: eventName, payload: payload)
        }
        Task.detached(priority: .background) {
            // Let initial UI load instantly before background maintenance runs.
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            guard !ScreenshotScanner.shared.isScanningActive else { return }
            _ = try? await MemoryGraphDatabase.shared.repairChromeTitlesIfNeeded()
            guard !ScreenshotScanner.shared.isScanningActive else { return }
            _ = try? await MemoryGraphDatabase.shared.backfillMissingEmbeddings(limit: 400)
            guard !ScreenshotScanner.shared.isScanningActive else { return }
            await PlaceGeofenceEngine.shared.reverseGeocodeEXIFClusters(database: .shared, maxClusters: 8)
        }
    }

    @objc nonisolated private func handleMemoryGraphDidChange() {
        if ScreenshotScanner.shared.isScanningActive {
            return
        }
        Task { @MainActor [weak self] in
            guard let self else { return }
            self.emitEvent(plugin: "ElizaPhotoGraph", event: "memoryChanged", payload: [String: Any]())
            self.emitEvent(plugin: "ElizaSafariExtension", event: "memoryChanged", payload: [String: Any]())
        }
    }

    @objc nonisolated private func handlePhotoLibraryOrForegroundChange() {
        if ScreenshotScanner.shared.isScanningActive {
            return
        }
        Task { @MainActor [weak self] in
            guard let self else { return }
            self.cachedOverview = nil
            self.emitEvent(plugin: "ElizaPhotoGraph", event: "memoryChanged", payload: [String: Any]())
        }
    }

    @objc private func handleKeyboardWillShow() {
        webView?.scrollView.contentOffset = .zero
        emitKeyboardState(shown: true)
    }

    @objc private func handleKeyboardWillHide() {
        webView?.scrollView.contentOffset = .zero
        emitKeyboardState(shown: false)
    }

    private func emitKeyboardState(shown: Bool) {
        let flag = shown ? "true" : "false"
        let js = """
        document.documentElement.dataset.alphaNativeKeyboard = '\(flag)';
        window.dispatchEvent(new CustomEvent('alpha-insets', { detail: { keyboard: \(flag) } }));
        """
        webView?.evaluateJavaScript(js, completionHandler: nil)
    }

    private struct ListenerBinding {
        let plugin: String
        let event: String
    }

    private var listeners: [String: ListenerBinding] = [:]
    private var activeStreams: Set<String> = []
    private var activeModelTasks: [String: Task<Void, Never>] = [:]
    private var activeRemoteStreamTasks: [String: Task<Void, Never>] = [:]
    private var lastProgressEmitAt: TimeInterval = 0
    private var lastRecordEmitAt: TimeInterval = 0
    private var cachedOverview: (screenshotsOnly: Bool, overview: ScreenshotLibraryOverview, fetchedAt: TimeInterval)?
    private static let hostModeDefaultsKey = "alpha.ios.remoteAgent.mode"
    private static let hostUrlDefaultsKey = "alpha.ios.remoteAgent.url"
    private static let hostTokenDefaultsKey = "alpha.ios.remoteAgent.token"
    private let isoFormatter: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        return f
    }()

    private struct PluginDescriptor {
        let name: String
        let promiseMethods: [String]
        let supportsListeners: Bool
    }

    private static let pluginDescriptors: [PluginDescriptor] = [
        PluginDescriptor(
            name: "AlphaDevice",
            promiseMethods: [
                "haptic",
                "copyText",
                "shareText",
                "diagnosticsFacts",
                "recommendedTimeout",
                "takeBillingReturn",
                "setSystemBarAppearance",
                "setAgentGoogleConsent",
                "textAsk",
                "closeTextAsk",
                "snapshot",
                "checkForUpdate",
                "installUpdate",
                "updateState",
                "activateUpdate",
                "continueUpdate",
                "openUpdatePermissionSettings",
                "setVolumeShutter",
                "settingsFacts",
                "openSettings",
                "passwordProviderStatus",
                "openPasswordProvider",
                "accessPermissionStatus",
                "requestAccessPermission",
            ],
            supportsListeners: true
        ),
        PluginDescriptor(
            name: "ElizaSecureStore",
            promiseMethods: [
                "get",
                "set",
                "remove",
                "compareAndExchange",
                "status",
                "read",
                "write",
                "delete",
            ],
            supportsListeners: false
        ),
        PluginDescriptor(
            name: "ElizaSignIn",
            promiseMethods: [
                "status",
                "getSession",
                "signOut",
                "startEmail",
                "startPhone",
                "startGoogle",
                "reauthenticate",
                "verify",
                "resend",
                "sendFactorCode",
                "cancel",
                "upgradeMailLease",
                "cancelMailLeaseUpgrade",
                "serviceInfo",
            ],
            supportsListeners: true
        ),
        PluginDescriptor(
            name: "ElizaCloud",
            promiseMethods: [
                "request",
                "readGrant",
                "cancel",
                "openExternal",
            ],
            supportsListeners: false
        ),
        PluginDescriptor(
            name: "ElizaAgent",
            promiseMethods: [
                "getStatus",
                "start",
                "stop",
                "restart",
                "request",
                "requestStream",
                "abort",
                "subscribeEvents",
                "unsubscribeEvents",
                "reviewRecovery",
                "archiveRecovery",
                "getHostConfig",
                "setHostConfig",
                "testHostConnection",
            ],
            supportsListeners: true
        ),
        PluginDescriptor(
            name: "AppleFoundationModel",
            promiseMethods: [
                "isAvailable",
                "generate",
                "generateStream",
                "abort",
                "embed",
            ],
            supportsListeners: true
        ),
        PluginDescriptor(
            name: "ElizaSafariExtension",
            promiseMethods: [
                "getStatus",
                "getCapturedPages",
                "updatePolicy",
                "enqueueAction",
                "analyzeActiveTab",
                "openUrl",
            ],
            supportsListeners: true
        ),
        PluginDescriptor(
            name: "ElizaPhotoGraph",
            promiseMethods: [
                "getStatus",
                "getInsights",
                "findSimilar",
                "enrichWithAI",
                "scanScreenshots",
                "pickPhotos",
                "selectMorePhotos",
                "openPhotoSettings",
                "resetSkipped",
                "cancelScan",
                "runDemoOCR",
                "searchMemory",
                "getSavedPlaces",
                "getUpcomingDeadlines",
                "armGeofences",
                "askMemory",
                "deleteRecord",
                "openUrl",
            ],
            supportsListeners: true
        ),
        PluginDescriptor(
            name: "AlphaVoiceCloud",
            promiseMethods: [
                "checkPermissions",
                "requestPermissions",
                "warmSpeechOutput",
                "localSpeechStatus",
                "holdSpeechEngine",
                "releaseSpeechEngineHold",
                "liveCaptureStatus",
                "startLiveCapture",
                "stopLiveCapture",
                "synthesizeLocal",
                "synthesizeLocalBrowserReading",
                "play",
                "setSpeechOutputMuted",
                "stopPlayback",
                "cancel",
                "startRecording",
                "stopRecording",
                "dictationForeground",
                "cancelRecording",
                "transcribeLocalRecording",
                "transcribeSavedNote",
                "transcribeVoicemail",
                "cancelVoicemailTranscription",
            ],
            supportsListeners: true
        ),
    ]

    static func bootstrapScript(demoSeed: Bool) -> String {
        let headersJSON = pluginDescriptors.map { descriptor -> String in
            var methods = descriptor.promiseMethods.map { #"{"name":"\#($0)","rtype":"promise"}"# }
            if descriptor.supportsListeners {
                methods.append(#"{"name":"addListener","rtype":"callback"}"#)
                methods.append(#"{"name":"removeListener","rtype":"promise"}"#)
            }
            return #"{"name":"\#(descriptor.name)","methods":[\#(methods.joined(separator: ","))]}"#
        }.joined(separator: ",")

        let demoSeedSnippet = demoSeed ? """
          try {
            if (!window.localStorage.getItem('alpha.aiMode')) {
              window.localStorage.setItem('alpha.aiMode', 'local');
            }
          } catch (_e) {}
        """ : ""

        return """
        (function() {
          if (window.Capacitor && window.Capacitor.__alphaIOS) return;
          \(demoSeedSnippet)
          const postToNative = function(payload) {
            try {
              const handler = window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.bridge;
              if (handler) handler.postMessage(payload);
            } catch (_e) {}
          };
          const reportLog = function(level, parts) {
            const text = parts.map(function(part) {
              if (part instanceof Error) return part.stack || part.message || String(part);
              if (typeof part === 'string') return part;
              try { return JSON.stringify(part); } catch (_e) { return String(part); }
            }).join(' ');
            postToNative({ logLevel: level, message: text });
          };
          const origError = console.error;
          console.error = function() {
            reportLog('error', Array.prototype.slice.call(arguments));
            return origError.apply(console, arguments);
          };
          window.addEventListener('error', function(ev) {
            reportLog('error', ['window.onerror:', ev.message, ev.filename, ev.lineno, ev.colno]);
          });
          window.addEventListener('unhandledrejection', function(ev) {
            reportLog('error', ['unhandledrejection:', ev.reason]);
          });
          document.addEventListener('securitypolicyviolation', function(ev) {
            if (ev && ev.blockedURI === 'eval') return;
            reportLog('error', ['CSP violation:', ev.violatedDirective, ev.blockedURI, ev.sourceFile, ev.lineNumber]);
          });

          const pending = new Map();
          const callbacks = new Map();
          let nextId = 1;
          window.__alphaResolveNative = function(id, ok, payload) {
            const entry = pending.get(id);
            if (!entry) return;
            pending.delete(id);
            if (ok) entry.resolve(payload);
            else entry.reject(new Error(typeof payload === 'string' ? payload : (payload && payload.message) || 'Native call failed'));
          };
          window.__alphaEmitCallback = function(id, payload) {
            const cb = callbacks.get(id);
            if (typeof cb === 'function') {
              try { cb(payload); } catch (_e) {}
            }
          };
          const nativePromise = function(pluginName, methodName, options) {
            if (methodName === 'removeListener') {
              if (options && options.callbackId) {
                const cid = String(options.callbackId);
                callbacks.delete(cid);
                postToNative({ removeListener: true, callbackId: cid });
              }
              return Promise.resolve();
            }
            return new Promise(function(resolve, reject) {
              const id = String(nextId++);
              pending.set(id, { resolve, reject });
              postToNative({
                callbackId: id,
                pluginName: pluginName,
                methodName: methodName,
                options: options || {}
              });
            });
          };
          const nativeCallback = function(pluginName, methodName, options, callback) {
            const id = String(nextId++);
            if (typeof callback === 'function') callbacks.set(id, callback);
            const eventName = (options && options.eventName) ? String(options.eventName) : String(methodName);
            postToNative({
              registerListener: true,
              callbackId: id,
              pluginName: pluginName,
              eventName: eventName
            });
            return id;
          };
          const headers = [\(headersJSON)];
          window.Capacitor = {
            __alphaIOS: true,
            __alphaIOSEngine: \(String(reflecting: OnDeviceIntelligence.activeEngineLabel)),
            PluginHeaders: headers,
            Plugins: {},
            getPlatform: function() { return 'ios'; },
            isNativePlatform: function() { return true; },
            nativePromise: nativePromise,
            nativeCallback: nativeCallback,
            convertFileSrc: function(filePath) { return filePath; }
          };
          const lockViewport = function() {
            let meta = document.querySelector('meta[name="viewport"]');
            if (!meta && document.head) {
              meta = document.createElement('meta');
              meta.setAttribute('name', 'viewport');
              document.head.appendChild(meta);
            }
            if (meta) {
              meta.setAttribute('content', 'width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no, viewport-fit=cover');
            }
          };
          if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', lockViewport, { once: true });
          } else {
            lockViewport();
          }
          document.addEventListener('gesturestart', function(ev) { ev.preventDefault(); }, { passive: false });
          document.addEventListener('gesturechange', function(ev) { ev.preventDefault(); }, { passive: false });
        })();
        """
    }

    func viewForZooming(in scrollView: UIScrollView) -> UIView? {
        nil
    }

    func scrollViewWillBeginZooming(_ scrollView: UIScrollView, with view: UIView?) {
        scrollView.pinchGestureRecognizer?.isEnabled = false
    }

    func scrollViewDidZoom(_ scrollView: UIScrollView) {
        if scrollView.zoomScale != 1.0 {
            scrollView.setZoomScale(1.0, animated: false)
        }
    }

    func scrollViewDidScroll(_ scrollView: UIScrollView) {
        if scrollView.contentOffset != .zero {
            scrollView.contentOffset = .zero
        }
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        webView.scrollView.minimumZoomScale = 1.0
        webView.scrollView.maximumZoomScale = 1.0
        webView.scrollView.pinchGestureRecognizer?.isEnabled = false
        webViewLogger.info("WKWebView finished navigation: \(webView.url?.absoluteString ?? "nil", privacy: .public)")
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        webViewLogger.error("WKWebView didFail navigation: \(error.localizedDescription, privacy: .public)")
        ElizaDiagnosticsLog.record("WKWebView didFail: \(error.localizedDescription)")
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        webViewLogger.error("WKWebView didFailProvisionalNavigation: \(error.localizedDescription, privacy: .public)")
        ElizaDiagnosticsLog.record("WKWebView didFailProvisional: \(error.localizedDescription)")
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        webViewLogger.error("WKWebView WebContent process terminated — cancelling active scan and reloading")
        ElizaDiagnosticsLog.record("WKWebView WebContent terminated — cancelling scan and reloading")
        ScreenshotScanner.shared.cancelScan()
        OnDeviceVoiceEngine.shared.stopPlayback(requestId: nil)
        listeners.removeAll()
        webView.reload()
    }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard let body = message.body as? [String: Any] else { return }

        if let logLevel = body["logLevel"] as? String, let logMsg = body["message"] as? String {
            if logLevel == "error" {
                webViewLogger.error("JS[\(logLevel, privacy: .public)]: \(logMsg, privacy: .public)")
                ElizaDiagnosticsLog.record("JS[error]: \(String(logMsg.prefix(400)))")
            } else {
                webViewLogger.info("JS[\(logLevel, privacy: .public)]: \(logMsg, privacy: .public)")
            }
            return
        }

        if (body["registerListener"] as? Bool) == true,
           let callbackId = body["callbackId"] as? String,
           let pluginName = body["pluginName"] as? String,
           let eventName = body["eventName"] as? String {
            listeners[callbackId] = ListenerBinding(plugin: pluginName, event: eventName)
            return
        }

        if (body["removeListener"] as? Bool) == true,
           let callbackId = body["callbackId"] as? String {
            listeners.removeValue(forKey: callbackId)
            return
        }

        guard let callbackId = body["callbackId"] as? String,
              let pluginName = body["pluginName"] as? String,
              let methodName = body["methodName"] as? String else {
            return
        }
        let options = (body["options"] as? [String: Any]) ?? [:]
        Task {
            do {
                let result = try await dispatch(plugin: pluginName, method: methodName, options: options)
                resolve(callbackId: callbackId, ok: true, payload: result)
            } catch {
                resolve(callbackId: callbackId, ok: false, payload: ["message": error.localizedDescription])
            }
        }
    }

    private static func safeJSONString(_ payload: Any, fallback: String) -> String {
        guard JSONSerialization.isValidJSONObject(payload),
              let jsonData = try? JSONSerialization.data(withJSONObject: payload, options: [.fragmentsAllowed]),
              let raw = String(data: jsonData, encoding: .utf8) else {
            return fallback
        }
        return raw
            .replacingOccurrences(of: "\u{2028}", with: "\\u2028")
            .replacingOccurrences(of: "\u{2029}", with: "\\u2029")
    }

    private func resolve(callbackId: String, ok: Bool, payload: Any) {
        let jsonStr = Self.safeJSONString(payload, fallback: "null")
        let js = "window.__alphaResolveNative(\(String(reflecting: callbackId)), \(ok ? "true" : "false"), \(jsonStr));"
        webView?.evaluateJavaScript(js) { _, error in
            if let error {
                ElizaDiagnosticsLog.record("resolve JS eval error (id=\(callbackId)): \(error.localizedDescription)")
            }
        }
    }

    private func emitEvent(plugin: String, event: String, payload: Any) {
        let matching = listeners.compactMap { key, binding in
            (binding.plugin == plugin && binding.event == event) ? key : nil
        }
        guard !matching.isEmpty else { return }
        let jsonStr = Self.safeJSONString(payload, fallback: "{}")
        for cid in matching {
            let js = "window.__alphaEmitCallback(\(String(reflecting: cid)), \(jsonStr));"
            webView?.evaluateJavaScript(js, completionHandler: nil)
        }
    }

    private static let assetQueryAllowed: CharacterSet = {
        var set = CharacterSet.alphanumerics
        set.insert(charactersIn: "-._~")
        return set
    }()

    private func assetImageURL(assetId: String, size: Int) -> String? {
        guard !assetId.isEmpty,
              let encoded = assetId.addingPercentEncoding(withAllowedCharacters: Self.assetQueryAllowed) else {
            return nil
        }
        return "capacitor://localhost/__eliza_asset?id=\(encoded)&size=\(size)"
    }

    private func serializeMemoryRecord(_ record: MemoryRecord, maxRawTextChars: Int = 2000) -> [String: Any] {
        let assetId = record.localAssetId?.trimmingCharacters(in: .whitespacesAndNewlines)
        let validAssetId = (assetId?.isEmpty == false) ? assetId : nil
        let thumbUrl = validAssetId.flatMap { assetImageURL(assetId: $0, size: 320) }
        let fullUrl = validAssetId.flatMap { assetImageURL(assetId: $0, size: 1400) }
        let boundedRawText: Any
        if record.rawText.isEmpty {
            boundedRawText = NSNull()
        } else if record.rawText.count > maxRawTextChars {
            boundedRawText = String(record.rawText.prefix(maxRawTextChars)) + "…"
        } else {
            boundedRawText = record.rawText
        }
        let safeLat: Any = (record.latitude?.isFinite == true) ? record.latitude! : NSNull()
        let safeLon: Any = (record.longitude?.isFinite == true) ? record.longitude! : NSNull()
        return [
            "id": record.id,
            "source": record.source.rawValue,
            "kind": record.kind.rawValue,
            "title": record.title,
            "summary": record.summary,
            "rawText": boundedRawText,
            "localAssetId": validAssetId ?? NSNull(),
            "thumbnailUrl": thumbUrl ?? NSNull(),
            "fullImageUrl": fullUrl ?? NSNull(),
            "url": record.url ?? NSNull(),
            "placeName": record.placeName ?? NSNull(),
            "merchant": record.merchant ?? NSNull(),
            "amountText": record.amountText ?? NSNull(),
            "latitude": safeLat,
            "longitude": safeLon,
            "deadlineAt": record.deadlineAt.map { isoFormatter.string(from: $0) } ?? NSNull(),
            "capturedAt": isoFormatter.string(from: record.capturedAt),
            "tags": record.tags,
        ]
    }

    private func serializeScanProgress(_ progress: ScreenshotScanProgress) -> [String: Any] {
        [
            "totalAssets": progress.totalInLibrary,
            "totalInLibrary": progress.totalInLibrary,
            "batchTotal": progress.batchTotal,
            "scannedAssets": progress.scannedInBatch,
            "scannedInBatch": progress.scannedInBatch,
            "newlyIndexed": progress.newlyIndexed,
            "skippedInBatch": progress.skippedInBatch,
            "remainingUnindexed": progress.remainingUnindexed,
            "isScanning": progress.isScanning,
            "wasCancelled": progress.wasCancelled,
            "statusText": progress.statusText,
        ]
    }

    private func openSafeExternalURL(_ raw: String?) async -> Bool {
        guard let urlStr = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
              !urlStr.isEmpty,
              let url = URL(string: urlStr),
              let scheme = url.scheme?.lowercased(),
              ["http", "https", "maps"].contains(scheme) else {
            return false
        }
        return await UIApplication.shared.open(url)
    }

    private func serializeSafariPage(_ record: MemoryRecord) -> [String: Any] {
        [
            "id": record.id,
            "url": record.url ?? "",
            "domain": record.domain ?? URL(string: record.url ?? "")?.host ?? "",
            "title": record.title,
            "summary": record.summary,
            "kind": record.kind.rawValue,
            "amountText": record.amountText ?? NSNull(),
            "capturedAt": isoFormatter.string(from: record.capturedAt),
        ]
    }

    private func readRemoteHostConfig() -> (mode: String, remoteUrl: String, token: String) {
        let defaults = UserDefaults.standard
        let mode = defaults.string(forKey: Self.hostModeDefaultsKey) == "remote" ? "remote" : "on-device"
        let url = (defaults.string(forKey: Self.hostUrlDefaultsKey) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let token = defaults.string(forKey: Self.hostTokenDefaultsKey) ?? ""
        return (mode, url, token)
    }

    private func writeRemoteHostConfig(mode: String, remoteUrl: String?, token: String?) -> [String: Any] {
        let defaults = UserDefaults.standard
        let normalizedUrl = (remoteUrl ?? defaults.string(forKey: Self.hostUrlDefaultsKey) ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let normalizedMode = (mode == "remote" && !normalizedUrl.isEmpty) ? "remote" : "on-device"
        defaults.set(normalizedMode, forKey: Self.hostModeDefaultsKey)
        defaults.set(normalizedUrl, forKey: Self.hostUrlDefaultsKey)
        if let token {
            let trimmedToken = token.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmedToken.isEmpty {
                defaults.removeObject(forKey: Self.hostTokenDefaultsKey)
            } else {
                defaults.set(trimmedToken, forKey: Self.hostTokenDefaultsKey)
            }
        }
        let hasToken = !(defaults.string(forKey: Self.hostTokenDefaultsKey) ?? "").isEmpty
        return [
            "mode": normalizedMode,
            "remoteUrl": normalizedUrl,
            "hasToken": hasToken,
        ]
    }

    private func buildRemoteURLRequest(baseUrl: String, token: String, method: String, path: String, options: [String: Any]) -> URLRequest? {
        let cleanBase = baseUrl.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let normalizedPath = path.hasPrefix("/") ? path : "/\(path)"
        guard let url = URL(string: "\(cleanBase)\(normalizedPath)") else { return nil }
        var req = URLRequest(url: url)
        req.httpMethod = method.uppercased()
        req.timeoutInterval = 30
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        if let headers = options["headers"] as? [String: String] {
            for (k, v) in headers {
                req.setValue(v, forHTTPHeaderField: k)
            }
        }
        if !token.isEmpty {
            req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        if let bodyObj = options["body"], JSONSerialization.isValidJSONObject(bodyObj) {
            req.httpBody = try? JSONSerialization.data(withJSONObject: bodyObj)
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        return req
    }

    private func testRemoteHostConnection(remoteUrl: String, token: String?) async -> [String: Any] {
        let started = Date()
        let effectiveToken = (token?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap { $0.isEmpty ? nil : $0 }
            ?? (UserDefaults.standard.string(forKey: Self.hostTokenDefaultsKey) ?? "")
        guard let req = buildRemoteURLRequest(baseUrl: remoteUrl, token: effectiveToken, method: "GET", path: "/api/health", options: [:]) else {
            return ["ok": false, "status": 0, "latencyMs": 0, "error": "Invalid agent URL."]
        }
        do {
            let (_, response) = try await URLSession.shared.data(for: req)
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            let latencyMs = Int(Date().timeIntervalSince(started) * 1000)
            let ok = (200...299).contains(status)
            return [
                "ok": ok,
                "status": status,
                "latencyMs": latencyMs,
                "error": ok ? NSNull() : "Agent returned HTTP \(status)",
            ]
        } catch {
            return [
                "ok": false,
                "status": 0,
                "latencyMs": Int(Date().timeIntervalSince(started) * 1000),
                "error": error.localizedDescription,
            ]
        }
    }

    private func forwardRemoteAgentRequest(method: String, path: String, options: [String: Any]) async -> [String: Any] {
        let cfg = readRemoteHostConfig()
        guard cfg.mode == "remote", !cfg.remoteUrl.isEmpty,
              let req = buildRemoteURLRequest(baseUrl: cfg.remoteUrl, token: cfg.token, method: method, path: path, options: options) else {
            return ["status": 503, "data": ["error": "remote_agent_not_configured"]]
        }
        do {
            let (data, response) = try await URLSession.shared.data(for: req)
            let status = (response as? HTTPURLResponse)?.statusCode ?? 502
            let decoded = (try? JSONSerialization.jsonObject(with: data)) ?? ["raw": String(data: data, encoding: .utf8) ?? ""]
            return ["status": status, "data": decoded]
        } catch {
            return ["status": 502, "data": ["error": error.localizedDescription]]
        }
    }

    private func startRemoteAgentStream(streamId: String, method: String, path: String, options: [String: Any]) {
        let cfg = readRemoteHostConfig()
        guard cfg.mode == "remote", !cfg.remoteUrl.isEmpty,
              let req = buildRemoteURLRequest(baseUrl: cfg.remoteUrl, token: cfg.token, method: method, path: path, options: options) else {
            emitEvent(plugin: "ElizaAgent", event: "streamEnd", payload: ["id": streamId, "kind": "failed"])
            return
        }
        activeStreams.insert(streamId)
        let task = Task { [weak self] in
            guard let self else { return }
            do {
                let (bytes, response) = try await URLSession.shared.bytes(for: req)
                let http = response as? HTTPURLResponse
                let status = http?.statusCode ?? 200
                var headers: [String: String] = [:]
                if let all = http?.allHeaderFields {
                    for (k, v) in all {
                        headers[String(describing: k).lowercased()] = String(describing: v)
                    }
                }
                self.emitEvent(plugin: "ElizaAgent", event: "streamData", payload: [
                    "id": streamId,
                    "kind": "head",
                    "status": status,
                    "headers": headers,
                ])
                var lineBuffer = Data()
                for try await byte in bytes {
                    if Task.isCancelled || !self.activeStreams.contains(streamId) { break }
                    lineBuffer.append(byte)
                    if byte == 0x0A || lineBuffer.count >= 1024 {
                        let chunk = lineBuffer.base64EncodedString()
                        lineBuffer.removeAll(keepingCapacity: true)
                        self.emitEvent(plugin: "ElizaAgent", event: "streamData", payload: [
                            "id": streamId,
                            "kind": "chunk",
                            "dataBase64": chunk,
                        ])
                    }
                }
                if !lineBuffer.isEmpty, self.activeStreams.contains(streamId) {
                    self.emitEvent(plugin: "ElizaAgent", event: "streamData", payload: [
                        "id": streamId,
                        "kind": "chunk",
                        "dataBase64": lineBuffer.base64EncodedString(),
                    ])
                }
                let stillActive = self.activeStreams.remove(streamId) != nil
                self.activeRemoteStreamTasks.removeValue(forKey: streamId)
                self.emitEvent(plugin: "ElizaAgent", event: "streamEnd", payload: [
                    "id": streamId,
                    "kind": stillActive ? "end" : "aborted",
                ])
            } catch {
                self.activeStreams.remove(streamId)
                self.activeRemoteStreamTasks.removeValue(forKey: streamId)
                self.emitEvent(plugin: "ElizaAgent", event: "streamEnd", payload: [
                    "id": streamId,
                    "kind": "failed",
                ])
            }
        }
        activeRemoteStreamTasks[streamId] = task
    }

    private func startFoundationModelStream(streamId: String, systemPrompt: String, prompt: String, maxTokens: Int?, temperature: Double?) {
        let task = Task { [weak self] in
            let result = await OnDeviceIntelligence.streamModelCompletion(
                systemPrompt: systemPrompt,
                prompt: prompt,
                maxTokens: maxTokens,
                temperature: temperature,
                onDelta: { [weak self] delta, cumulative in
                    await MainActor.run { [weak self] in
                        self?.emitEvent(plugin: "AppleFoundationModel", event: "streamDelta", payload: [
                            "id": streamId,
                            "delta": delta,
                            "text": cumulative,
                        ])
                    }
                }
            )
            await MainActor.run { [weak self] in
                guard let self else { return }
                self.activeModelTasks.removeValue(forKey: streamId)
                self.emitEvent(plugin: "AppleFoundationModel", event: "streamDone", payload: [
                    "id": streamId,
                    "text": result.text,
                    "engine": result.engine,
                    "available": result.available,
                    "finishReason": result.finishReason,
                ])
            }
        }
        activeModelTasks[streamId] = task
    }

    private func alphaSettingsFacts() async -> [String: Any] {
        let cameraAuthorized = AVCaptureDevice.authorizationStatus(for: .video) == .authorized
        let micAuthorized = AVAudioApplication.shared.recordPermission == .granted
        let notifSettings = await UNUserNotificationCenter.current().notificationSettings()
        let notifAuthorized: Bool = {
            switch notifSettings.authorizationStatus {
            case .authorized, .provisional, .ephemeral:
                return true
            default:
                return false
            }
        }()
        return [
            "startupPermissionDefaults": false,
            "systemUpdaterAvailable": false,
            "bootCount": 0,
            "permissions": [
                "Camera": cameraAuthorized,
                "Microphone": micAuthorized,
                "Notifications": notifAuthorized,
            ],
        ]
    }

    private func accessPermissionState(for permission: String) async -> String {
        switch permission.lowercased() {
        case "camera":
            switch AVCaptureDevice.authorizationStatus(for: .video) {
            case .authorized:
                return "granted"
            case .denied, .restricted:
                return "denied"
            case .notDetermined:
                return "prompt"
            @unknown default:
                return "prompt"
            }
        case "microphone":
            switch AVAudioApplication.shared.recordPermission {
            case .granted:
                return "granted"
            case .denied:
                return "denied"
            case .undetermined:
                return "prompt"
            @unknown default:
                return "prompt"
            }
        case "notifications":
            let settings = await UNUserNotificationCenter.current().notificationSettings()
            switch settings.authorizationStatus {
            case .authorized, .provisional, .ephemeral:
                return "granted"
            case .denied:
                return "denied"
            case .notDetermined:
                return "prompt"
            @unknown default:
                return "prompt"
            }
        default:
            return "denied"
        }
    }

    private func requestAccessPermissionState(for permission: String) async -> String {
        switch permission.lowercased() {
        case "camera":
            let status = AVCaptureDevice.authorizationStatus(for: .video)
            if status == .authorized { return "granted" }
            if status == .denied || status == .restricted { return "denied" }
            let granted = await AVCaptureDevice.requestAccess(for: .video)
            return granted ? "granted" : "denied"
        case "microphone":
            let status = AVAudioApplication.shared.recordPermission
            if status == .granted { return "granted" }
            if status == .denied { return "denied" }
            let granted: Bool = await withCheckedContinuation { cont in
                AVAudioApplication.requestRecordPermission { ok in
                    cont.resume(returning: ok)
                }
            }
            return granted ? "granted" : "denied"
        case "notifications":
            let settings = await UNUserNotificationCenter.current().notificationSettings()
            switch settings.authorizationStatus {
            case .authorized, .provisional, .ephemeral:
                return "granted"
            case .denied:
                return "denied"
            case .notDetermined:
                let granted = (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .badge, .sound])) ?? false
                return granted ? "granted" : "denied"
            @unknown default:
                return "denied"
            }
        default:
            return "denied"
        }
    }

    private func dispatch(plugin: String, method: String, options: [String: Any]) async throws -> Any {
        switch (plugin, method) {
        case ("AlphaDevice", "haptic"):
            AlphaDeviceCore.triggerHaptic(kind: (options["kind"] as? String) ?? "light")
            return ["ok": true]
        case ("AlphaDevice", "copyText"):
            AlphaDeviceCore.copyText((options["text"] as? String) ?? "")
            return ["ok": true]
        case ("AlphaDevice", "shareText"):
            let opened = AlphaDeviceCore.shareText(
                title: (options["title"] as? String) ?? "",
                text: (options["text"] as? String) ?? ""
            )
            return ["status": opened ? "opened" : "cancelled"]
        case ("AlphaDevice", "diagnosticsFacts"):
            return AlphaDeviceCore.diagnosticsFacts()
        case ("AlphaDevice", "recommendedTimeout"):
            let base = (options["baseMs"] as? Int) ?? 5000
            return ["timeoutMs": base]
        case ("AlphaDevice", "takeBillingReturn"):
            return ["session": NSNull()]
        case ("AlphaDevice", "setSystemBarAppearance"):
            if let dark = options["dark"] as? Bool {
                appearance?.isDark = dark
            }
            return ["ok": true]
        case ("AlphaDevice", "setAgentGoogleConsent"),
             ("AlphaDevice", "activateUpdate"),
             ("AlphaDevice", "continueUpdate"),
             ("AlphaDevice", "setVolumeShutter"):
            return ["ok": true]
        case ("AlphaDevice", "textAsk"):
            return ["ticket": 0]
        case ("AlphaDevice", "closeTextAsk"):
            return ["closed": true]
        case ("AlphaDevice", "settingsFacts"):
            return await self.alphaSettingsFacts()
        case ("AlphaDevice", "openSettings"):
            if let url = URL(string: UIApplication.openSettingsURLString) {
                let opened = await UIApplication.shared.open(url)
                return ["status": opened ? "opened" : "failed", "specific": false]
            }
            return ["status": "failed", "specific": false]
        case ("AlphaDevice", "passwordProviderStatus"):
            return [
                "installation": "absent",
                "selection": "none",
                "support": "unavailable",
            ]
        case ("AlphaDevice", "openPasswordProvider"):
            return ["opened": false]
        case ("AlphaDevice", "accessPermissionStatus"):
            let permission = (options["permission"] as? String) ?? ""
            return ["state": await self.accessPermissionState(for: permission)]
        case ("AlphaDevice", "requestAccessPermission"):
            let permission = (options["permission"] as? String) ?? ""
            return ["state": await self.requestAccessPermissionState(for: permission)]
        case ("AlphaDevice", "snapshot"):
            return [
                "appVersionCode": 1,
                "appSigner": "ios-ad-hoc",
                "appAutomaticUpdates": "unsupported",
            ]
        case ("AlphaDevice", "checkForUpdate"):
            return [String: Any]()
        case ("AlphaDevice", "installUpdate"),
             ("AlphaDevice", "openUpdatePermissionSettings"):
            return ["status": "unsupported"]
        case ("AlphaDevice", "updateState"):
            return [
                "pending": false,
                "automatic": false,
                "canContinue": false,
                "resume": false,
                "idle": true,
            ]

        case ("ElizaSecureStore", "read"), ("ElizaSecureStore", "get"):
            let slot = (options["key"] as? String) ?? (options["slot"] as? String) ?? ""
            do {
                if let value = try ElizaSecureStoreCore.shared.read(slot: slot) {
                    return ["ok": true, "value": value]
                }
                return ["ok": false, "error": "not_found"]
            } catch {
                return ["ok": false, "error": "denied"]
            }
        case ("ElizaSecureStore", "write"), ("ElizaSecureStore", "set"):
            let slot = (options["key"] as? String) ?? (options["slot"] as? String) ?? ""
            let value = (options["value"] as? String) ?? ""
            do {
                try ElizaSecureStoreCore.shared.write(slot: slot, value: value)
                return ["ok": true, "outcome": "Written"]
            } catch ElizaSecureStoreError.sizeLimitExceeded {
                return ["ok": false, "error": "storage_full", "outcome": "CapacityRefused"]
            } catch {
                return ["ok": false, "error": "denied", "outcome": "Refused"]
            }
        case ("ElizaSecureStore", "remove"), ("ElizaSecureStore", "delete"):
            let slot = (options["key"] as? String) ?? (options["slot"] as? String) ?? ""
            do {
                try ElizaSecureStoreCore.shared.remove(slot: slot)
                return ["ok": true, "outcome": "Removed"]
            } catch {
                return ["ok": false, "error": "denied", "outcome": "Refused"]
            }
        case ("ElizaSecureStore", "compareAndExchange"):
            let slot = (options["key"] as? String) ?? (options["slot"] as? String) ?? ""
            let expected = options["expected"] as? String
            let value = options["value"] as? String
            do {
                let current = try ElizaSecureStoreCore.shared.read(slot: slot)
                if current != expected {
                    return ["ok": false, "error": "conflict", "outcome": "Conflict"]
                }
                if let value {
                    try ElizaSecureStoreCore.shared.write(slot: slot, value: value)
                    return ["ok": true, "outcome": "Written"]
                } else {
                    try ElizaSecureStoreCore.shared.remove(slot: slot)
                    return ["ok": true, "outcome": "Removed"]
                }
            } catch ElizaSecureStoreError.sizeLimitExceeded {
                return ["ok": false, "error": "storage_full", "outcome": "CapacityRefused"]
            } catch {
                return ["ok": false, "error": "denied", "outcome": "Refused"]
            }
        case ("ElizaSecureStore", "status"):
            return [
                "ok": true,
                "available": true,
                "backend": "android_keystore",
                "accessibility": "credential_encrypted_device_only",
                "synchronized": false,
                "accessGroup": "app_only",
            ]

        case ("ElizaSignIn", "status"), ("ElizaSignIn", "getSession"):
            let env = (options["environment"] as? String) ?? "production"
            let token = ElizaSignInCore.shared.loadAuthToken()
            let account: [String: Any]
            if let token, !token.isEmpty {
                account = [
                    "signedIn": true,
                    "userId": "ios-owner",
                    "organizationId": "alpha-ios",
                    "credentialId": "ios-cred-\(token.prefix(8))",
                    "keyExpiresAt": Int(Date().timeIntervalSince1970 * 1000) + 86_400_000,
                ]
            } else {
                account = ["signedIn": false]
            }
            return [
                "environment": env,
                "methodsKnown": true,
                "email": true,
                "sms": true,
                "google": true,
                "googleMode": "browser",
                "account": account,
            ]
        case ("ElizaSignIn", "signOut"):
            ElizaSignInCore.shared.clearAuthToken()
            return ["account": ["signedIn": false]]
        case ("ElizaSignIn", "cancel"), ("ElizaSignIn", "cancelMailLeaseUpgrade"):
            return ["cancelled": true]
        case ("ElizaSignIn", "serviceInfo"):
            return ["outcome": "service_unavailable"]
        case ("ElizaSignIn", "startEmail"),
             ("ElizaSignIn", "startPhone"),
             ("ElizaSignIn", "startGoogle"),
             ("ElizaSignIn", "reauthenticate"),
             ("ElizaSignIn", "verify"),
             ("ElizaSignIn", "resend"),
             ("ElizaSignIn", "upgradeMailLease"):
            return [
                "request": 1,
                "attempt": (options["attempt"] as? Int) ?? 1,
                "verdict": "ended",
                "problem": "unavailable",
            ]
        case ("ElizaSignIn", "sendFactorCode"):
            return ["attempt": (options["attempt"] as? Int) ?? 1]

        case ("ElizaSafariExtension", "getStatus"):
            let policy = SafariBridgeStore.loadPolicy()
            let active = SafariBridgeStore.loadActiveTab()
            let stats = (try? await MemoryGraphDatabase.shared.stats()) ?? MemoryGraphStats()
            return [
                "ok": true,
                "engine": OnDeviceIntelligence.activeEngineLabel,
                "passiveCaptureEnabled": policy.passiveCaptureEnabled,
                "overlayPillEnabled": policy.overlayPillEnabled,
                "allowedDomains": policy.allowedDomains,
                "blockedDomains": policy.blockedDomains,
                "activeTabUrl": active?.url ?? NSNull(),
                "activeTabTitle": active?.title ?? NSNull(),
                "capturedCount": stats.safariCount,
            ]
        case ("ElizaSafariExtension", "getCapturedPages"):
            let query = (options["query"] as? String) ?? ""
            let limit = (options["limit"] as? Int) ?? 200
            let records = (try? await MemoryGraphDatabase.shared.search(query: query, sources: [.safariPage], limit: limit)) ?? []
            return ["pages": records.map(serializeSafariPage)]
        case ("ElizaSafariExtension", "updatePolicy"):
            var policy = SafariBridgeStore.loadPolicy()
            if let passive = options["passiveCaptureEnabled"] as? Bool {
                policy.passiveCaptureEnabled = passive
            }
            if let overlay = options["overlayPillEnabled"] as? Bool {
                policy.overlayPillEnabled = overlay
            }
            if let allowed = options["allowedDomains"] as? [String] {
                policy.allowedDomains = allowed
            }
            if let blocked = options["blockedDomains"] as? [String] {
                policy.blockedDomains = blocked
            }
            SafariBridgeStore.savePolicy(policy)
            return ["ok": true]
        case ("ElizaSafariExtension", "enqueueAction"):
            let approved = (options["approvedByOwner"] as? Bool) ?? false
            let domain = (options["targetDomain"] as? String) ?? ""
            let policy = SafariBridgeStore.loadPolicy()
            guard approved, !domain.isEmpty, !policy.isBlocked(domain) else {
                return ["ok": false, "id": ""]
            }
            let kindRaw = (options["kind"] as? String) ?? "extract"
            let kind = SafariBrowserActionKind(rawValue: kindRaw) ?? .extract
            let req = SafariActionRequest(
                id: (options["id"] as? String) ?? UUID().uuidString,
                kind: kind,
                targetDomain: domain,
                selector: options["selector"] as? String,
                value: options["value"] as? String,
                url: options["url"] as? String,
                reason: (options["reason"] as? String) ?? "Owner-approved Safari action",
                approvedByOwner: true
            )
            SafariBridgeStore.enqueueAction(req)
            return ["ok": true, "id": req.id]
        case ("ElizaSafariExtension", "analyzeActiveTab"):
            guard let tab = SafariBridgeStore.loadActiveTab() else {
                return ["ok": false, "answer": "No active Safari tab captured yet.", "engine": OnDeviceIntelligence.activeEngineLabel]
            }
            let related = (try? await MemoryGraphDatabase.shared.search(query: tab.title, limit: 5)) ?? []
            let ans = await OnDeviceIntelligence.analyzeWebPage(
                title: tab.title,
                url: tab.url,
                text: tab.text,
                question: options["question"] as? String,
                relatedMemories: related
            )
            return ["ok": true, "answer": ans.answer, "engine": ans.engineUsed]

        case ("ElizaSafariExtension", "openUrl"):
            let opened = await openSafeExternalURL(options["url"] as? String)
            return ["opened": opened]

        case ("ElizaPhotoGraph", "getStatus"):
            let screenshotsOnly = (options["screenshotsOnly"] as? Bool) ?? true
            let stats = (try? await MemoryGraphDatabase.shared.stats()) ?? MemoryGraphStats()
            let overview = await ScreenshotScanner.shared.libraryOverview(screenshotsOnly: screenshotsOnly)
            cachedOverview = (screenshotsOnly, overview, Date().timeIntervalSinceReferenceDate)
            return [
                "totalCount": stats.totalCount,
                "screenshotCount": stats.screenshotCount,
                "safariCount": stats.safariCount,
                "totalInLibrary": overview.totalInLibrary,
                "remainingUnindexed": overview.remainingUnindexed,
                "skippedCount": overview.skippedCount,
                "photoAccess": overview.authorizationStatus.elizaAccessLevel.rawValue,
                "isScanning": ScreenshotScanner.shared.isScanningActive,
                "engine": OnDeviceIntelligence.activeEngineLabel,
            ]
        case ("ElizaPhotoGraph", "scanScreenshots"):
            let screenshotsOnly = (options["screenshotsOnly"] as? Bool) ?? true
            let requestedBatch = (options["batchSize"] as? Int) ?? (options["limit"] as? Int) ?? 0
            let batchSize = requestedBatch <= 0 ? 0 : requestedBatch
            cachedOverview = nil
            ElizaDiagnosticsLog.record("Bridge ElizaPhotoGraph.scanScreenshots screenshotsOnly=\(screenshotsOnly) batchSize=\(batchSize) active=\(ScreenshotScanner.shared.isScanningActive)")

            lastProgressEmitAt = 0
            lastRecordEmitAt = 0
            let res = try await ScreenshotScanner.shared.scanLibrary(
                screenshotsOnly: screenshotsOnly,
                batchSize: batchSize,
                database: .shared,
                onProgress: { [weak self] progress in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        let now = Date().timeIntervalSinceReferenceDate
                        if !progress.isScanning || progress.scannedInBatch <= 1 || (now - self.lastProgressEmitAt) >= 0.25 {
                            self.lastProgressEmitAt = now
                            self.emitEvent(
                                plugin: "ElizaPhotoGraph",
                                event: "scanProgress",
                                payload: self.serializeScanProgress(progress)
                            )
                        }
                    }
                },
                onRecordIndexed: { [weak self] record in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        let now = Date().timeIntervalSinceReferenceDate
                        if (now - self.lastRecordEmitAt) >= 0.5 {
                            self.lastRecordEmitAt = now
                            self.emitEvent(
                                plugin: "ElizaPhotoGraph",
                                event: "memoryChanged",
                                payload: ["record": self.serializeMemoryRecord(record, maxRawTextChars: 1200)]
                            )
                        }
                    }
                }
            )
            emitEvent(
                plugin: "ElizaPhotoGraph",
                event: "scanProgress",
                payload: serializeScanProgress(res)
            )
            emitEvent(plugin: "ElizaPhotoGraph", event: "memoryChanged", payload: [String: Any]())
            return serializeScanProgress(res)
        case ("ElizaPhotoGraph", "pickPhotos"):
            let requestedLimit = (options["limit"] as? Int) ?? 0
            cachedOverview = nil
            ElizaDiagnosticsLog.record("Bridge ElizaPhotoGraph.pickPhotos limit=\(requestedLimit)")
            let coordinator = AlphaPhotoPickerCoordinator()
            let results = await coordinator.present(limit: requestedLimit)
            guard !results.isEmpty else {
                return [
                    "totalAssets": 0,
                    "totalInLibrary": 0,
                    "batchTotal": 0,
                    "scannedAssets": 0,
                    "scannedInBatch": 0,
                    "newlyIndexed": 0,
                    "skippedInBatch": 0,
                    "remainingUnindexed": 0,
                    "isScanning": false,
                    "wasCancelled": true,
                    "statusText": "",
                ]
            }
            lastProgressEmitAt = 0
            lastRecordEmitAt = 0
            let res = try await ScreenshotScanner.shared.indexPickedStream(
                totalCount: results.count,
                database: .shared,
                nextItem: { index in
                    await AlphaPhotoPickerCoordinator.loadPickedInput(from: results[index])
                },
                onProgress: { [weak self] progress in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        let now = Date().timeIntervalSinceReferenceDate
                        if !progress.isScanning || progress.scannedInBatch <= 1 || (now - self.lastProgressEmitAt) >= 0.25 {
                            self.lastProgressEmitAt = now
                            self.emitEvent(
                                plugin: "ElizaPhotoGraph",
                                event: "scanProgress",
                                payload: self.serializeScanProgress(progress)
                            )
                        }
                    }
                },
                onRecordIndexed: { [weak self] record in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        let now = Date().timeIntervalSinceReferenceDate
                        if (now - self.lastRecordEmitAt) >= 0.4 {
                            self.lastRecordEmitAt = now
                            self.emitEvent(
                                plugin: "ElizaPhotoGraph",
                                event: "memoryChanged",
                                payload: ["record": self.serializeMemoryRecord(record, maxRawTextChars: 1200)]
                            )
                        }
                    }
                }
            )
            emitEvent(
                plugin: "ElizaPhotoGraph",
                event: "scanProgress",
                payload: serializeScanProgress(res)
            )
            emitEvent(plugin: "ElizaPhotoGraph", event: "memoryChanged", payload: [String: Any]())
            return serializeScanProgress(res)
        case ("ElizaPhotoGraph", "selectMorePhotos"):
            let started = PhotoLibraryAccessHelper.presentLimitedLibraryPicker { [weak self] _ in
                self?.emitEvent(plugin: "ElizaPhotoGraph", event: "memoryChanged", payload: [String: Any]())
            }
            return ["ok": started]
        case ("ElizaPhotoGraph", "openPhotoSettings"):
            let opened = PhotoLibraryAccessHelper.openAppSettings()
            return ["opened": opened]
        case ("ElizaPhotoGraph", "resetSkipped"):
            cachedOverview = nil
            await ScreenshotScanner.shared.resetSkippedAssets(database: .shared)
            emitEvent(plugin: "ElizaPhotoGraph", event: "memoryChanged", payload: [String: Any]())
            return ["ok": true]
        case ("ElizaPhotoGraph", "cancelScan"):
            cachedOverview = nil
            let live = ScreenshotScanner.shared.currentScanProgress
            ElizaDiagnosticsLog.record("Bridge ElizaPhotoGraph.cancelScan")
            ScreenshotScanner.shared.cancelScan()
            emitEvent(plugin: "ElizaPhotoGraph", event: "scanProgress", payload: [
                "totalAssets": live?.totalInLibrary ?? 0,
                "totalInLibrary": live?.totalInLibrary ?? 0,
                "batchTotal": 0,
                "scannedAssets": 0,
                "scannedInBatch": 0,
                "newlyIndexed": 0,
                "skippedInBatch": 0,
                "remainingUnindexed": live?.remainingUnindexed ?? 0,
                "isScanning": false,
                "wasCancelled": true,
                "statusText": "Scan stopped",
            ])
            return ["ok": true, "cancelled": true]
        case ("ElizaPhotoGraph", "runDemoOCR"):
            cachedOverview = nil
            let count = try await ScreenshotScanner.shared.runLiveVisionOCRSamplePack()
            emitEvent(plugin: "ElizaPhotoGraph", event: "memoryChanged", payload: [String: Any]())
            return ["indexed": count]
        case ("ElizaPhotoGraph", "searchMemory"):
            let query = (options["query"] as? String) ?? ""
            let limit = max(1, min((options["limit"] as? Int) ?? 400, 1000))
            let screenshotsOnly = (options["screenshotsOnly"] as? Bool) ?? true
            let records = (try? await MemoryGraphDatabase.shared.search(query: query, limit: limit)) ?? []
            let stats = (try? await MemoryGraphDatabase.shared.stats()) ?? MemoryGraphStats()
            let now = Date().timeIntervalSinceReferenceDate
            let remainingUnindexed: Int
            if let cached = cachedOverview,
               cached.screenshotsOnly == screenshotsOnly,
               (now - cached.fetchedAt) < 5.0 || !query.isEmpty {
                remainingUnindexed = cached.overview.remainingUnindexed
            } else if !query.isEmpty {
                remainingUnindexed = cachedOverview?.overview.remainingUnindexed ?? 0
            } else {
                let overview = await ScreenshotScanner.shared.libraryOverview(screenshotsOnly: screenshotsOnly)
                cachedOverview = (screenshotsOnly, overview, Date().timeIntervalSinceReferenceDate)
                remainingUnindexed = overview.remainingUnindexed
            }
            return [
                "records": records.map { serializeMemoryRecord($0, maxRawTextChars: 2000) },
                "totalCount": stats.totalCount,
                "remainingUnindexed": remainingUnindexed,
            ]
        case ("ElizaPhotoGraph", "getSavedPlaces"):
            let places = (try? await MemoryGraphDatabase.shared.geoTaggedRecords()) ?? []
            return ["places": places.map { serializeMemoryRecord($0) }]
        case ("ElizaPhotoGraph", "getUpcomingDeadlines"):
            let withinDays = (options["withinDays"] as? Int) ?? 30
            let deadlines = (try? await MemoryGraphDatabase.shared.upcomingDeadlines(withinDays: withinDays)) ?? []
            return ["deadlines": deadlines.map { serializeMemoryRecord($0) }]
        case ("ElizaPhotoGraph", "armGeofences"):
            await PlaceGeofenceEngine.shared.syncGeofencesAndDeadlines(database: .shared)
            let places = (try? await MemoryGraphDatabase.shared.geoTaggedRecords()) ?? []
            return ["ok": true, "armedCount": min(18, places.count)]
        case ("ElizaPhotoGraph", "getInsights"):
            let insights = (try? await MemoryGraphDatabase.shared.computeInsights()) ?? MemoryGraphInsights()
            return [
                "totalCount": insights.totalCount,
                "receiptCount": insights.receiptCount,
                "totalSpendAmount": insights.totalSpendAmount,
                "totalSpendFormatted": insights.totalSpendFormatted,
                "placesCount": insights.placesCount,
                "geoPlacesCount": insights.geoPlacesCount,
                "upcomingDeadlinesCount": insights.upcomingDeadlinesCount,
                "visualIndexedCount": insights.visualIndexedCount,
                "vectorIndexedCount": insights.vectorIndexedCount,
                "appleIntelligenceAvailable": insights.appleIntelligenceAvailable,
                "activeModels": insights.activeModels,
            ]
        case ("ElizaPhotoGraph", "findSimilar"):
            let id = (options["id"] as? String) ?? ""
            let limit = max(1, min((options["limit"] as? Int) ?? 8, 20))
            let matches = (try? await MemoryGraphDatabase.shared.findSimilar(toRecordId: id, limit: limit)) ?? []
            return [
                "matches": matches.map { match -> [String: Any] in
                    [
                        "record": serializeMemoryRecord(match.record, maxRawTextChars: 1000),
                        "score": Double(match.score),
                        "matchKind": match.matchKind,
                    ]
                },
            ]
        case ("ElizaPhotoGraph", "enrichWithAI"):
            let limit = max(1, min((options["limit"] as? Int) ?? 15, 50))
            let count = await OnDeviceIntelligence.enrichPendingRecords(database: .shared, limit: limit)
            if count > 0 {
                emitEvent(plugin: "ElizaPhotoGraph", event: "memoryChanged", payload: [String: Any]())
            }
            return ["enrichedCount": count]
        case ("ElizaPhotoGraph", "askMemory"):
            let q = (options["question"] as? String) ?? ""
            let matches = (try? await MemoryGraphDatabase.shared.search(query: q, limit: 8)) ?? []
            let ans = await OnDeviceIntelligence.askMemory(question: q, records: matches)
            return [
                "answer": ans.answer,
                "engine": ans.engineUsed,
                "citedRecords": ans.citedRecords.map { serializeMemoryRecord($0, maxRawTextChars: 1200) },
            ]
        case ("ElizaPhotoGraph", "deleteRecord"):
            let id = (options["id"] as? String) ?? ""
            guard !id.isEmpty else { return ["ok": false] }
            cachedOverview = nil
            let existing = try? await MemoryGraphDatabase.shared.get(id: id)
            try await MemoryGraphDatabase.shared.delete(id: id)
            if let assetId = existing?.localAssetId, !assetId.isEmpty {
                AssetImageCache.shared.removeCachedImages(forAssetId: assetId)
            }
            let stats = (try? await MemoryGraphDatabase.shared.stats()) ?? MemoryGraphStats()
            let overview = await ScreenshotScanner.shared.libraryOverview(screenshotsOnly: true)
            emitEvent(plugin: "ElizaPhotoGraph", event: "memoryChanged", payload: [
                "deletedId": id,
                "totalCount": stats.totalCount,
                "remainingUnindexed": overview.remainingUnindexed,
            ])
            return ["ok": true]
        case ("ElizaPhotoGraph", "openUrl"):
            let opened = await openSafeExternalURL(options["url"] as? String)
            return ["opened": opened]

        case ("ElizaCloud", "request"):
            let path = (options["target"] as? String) ?? (options["path"] as? String) ?? "/api/health"
            let httpMethod = (options["method"] as? String) ?? "GET"
            let headers = (options["headers"] as? [String: String]) ?? [:]
            let bodyStr = options["body"] as? String
            let res = try await ElizaCloudAgentProxy.shared.forward(ElizaAgentRequest(
                path: path,
                method: httpMethod,
                headers: headers,
                body: bodyStr?.data(using: .utf8)
            ))
            let encodedBody = Data(res.body.utf8).base64EncodedString()
            var payload: [String: Any] = ["status": res.status, "body": encodedBody]
            if let ct = res.headers["Content-Type"] ?? res.headers["content-type"] {
                payload["contentType"] = ct
            }
            return payload
        case ("ElizaCloud", "cancel"):
            return ["ok": true]
        case ("ElizaCloud", "readGrant"):
            return ["data": "", "done": true]
        case ("ElizaCloud", "openExternal"):
            if let urlStr = options["url"] as? String, let url = URL(string: urlStr) {
                await UIApplication.shared.open(url)
            }
            return ["opened": true]

        case ("AlphaVoiceCloud", "checkPermissions"):
            return ["microphone": OnDeviceVoiceEngine.shared.checkPermissions()]
        case ("AlphaVoiceCloud", "requestPermissions"):
            let status = await OnDeviceVoiceEngine.shared.requestPermissions()
            return ["microphone": status]
        case ("AlphaVoiceCloud", "warmSpeechOutput"):
            OnDeviceVoiceEngine.shared.warmSpeechOutput()
            return ["ok": true]
        case ("AlphaVoiceCloud", "localSpeechStatus"):
            let ttsOnly = (options["ttsOnly"] as? Bool) ?? false
            let status = OnDeviceVoiceEngine.shared.localSpeechStatus(ttsOnly: ttsOnly)
            return ["ready": status.ready, "ttsReady": status.ttsReady]
        case ("AlphaVoiceCloud", "holdSpeechEngine"):
            return ["held": true]
        case ("AlphaVoiceCloud", "releaseSpeechEngineHold"):
            return ["ok": true]
        case ("AlphaVoiceCloud", "liveCaptureStatus"):
            let status = OnDeviceVoiceEngine.shared.liveCaptureStatus()
            return ["available": status.available, "nativeTransport": status.nativeTransport]
        case ("AlphaVoiceCloud", "startLiveCapture"):
            let captureId = (options["captureId"] as? String) ?? UUID().uuidString
            let bargeIn = (options["bargeIn"] as? Bool) ?? true
            let res = await OnDeviceVoiceEngine.shared.startLiveCapture(captureId: captureId, bargeIn: bargeIn)
            return [
                "captureId": res.captureId,
                "nativeAsr": res.nativeAsr,
                "echoCancelled": res.echoCancelled,
            ]
        case ("AlphaVoiceCloud", "stopLiveCapture"):
            let captureId = (options["captureId"] as? String) ?? ""
            let discard = (options["discard"] as? Bool) ?? false
            let res = OnDeviceVoiceEngine.shared.stopLiveCapture(captureId: captureId, discard: discard)
            return ["captureId": res.captureId, "serverClosed": res.serverClosed]
        case ("AlphaVoiceCloud", "synthesizeLocal"):
            let requestId = (options["requestId"] as? String) ?? UUID().uuidString
            let text = (options["text"] as? String) ?? ""
            let replace = (options["replace"] as? Bool) ?? false
            let playbackId = OnDeviceVoiceEngine.shared.synthesizeLocal(requestId: requestId, text: text, replace: replace)
            return ["playbackId": playbackId]
        case ("AlphaVoiceCloud", "synthesizeLocalBrowserReading"):
            let requestId = (options["requestId"] as? String) ?? UUID().uuidString
            let text = (options["text"] as? String) ?? ""
            let playbackId = OnDeviceVoiceEngine.shared.synthesizeLocal(requestId: requestId, text: text, replace: false)
            return ["playbackId": playbackId, "execution": "device"]
        case ("AlphaVoiceCloud", "play"):
            let playbackId = (options["playbackId"] as? String) ?? ""
            let replace = (options["replace"] as? Bool) ?? false
            OnDeviceVoiceEngine.shared.play(playbackId: playbackId, replace: replace)
            return ["ok": true]
        case ("AlphaVoiceCloud", "setSpeechOutputMuted"):
            let muted = (options["muted"] as? Bool) ?? false
            OnDeviceVoiceEngine.shared.setSpeechOutputMuted(muted)
            return ["ok": true]
        case ("AlphaVoiceCloud", "stopPlayback"):
            OnDeviceVoiceEngine.shared.stopPlayback(requestId: options["requestId"] as? String)
            return ["ok": true]
        case ("AlphaVoiceCloud", "cancel"):
            OnDeviceVoiceEngine.shared.stopPlayback(requestId: options["requestId"] as? String)
            return ["ok": true]
        case ("AlphaVoiceCloud", "startRecording"):
            if let recId = await OnDeviceVoiceEngine.shared.startRecording() {
                return ["recordingId": recId]
            }
            return ["recordingId": ""]
        case ("AlphaVoiceCloud", "stopRecording"):
            return OnDeviceVoiceEngine.shared.stopRecording()
        case ("AlphaVoiceCloud", "dictationForeground"):
            return ["available": true]
        case ("AlphaVoiceCloud", "cancelRecording"):
            OnDeviceVoiceEngine.shared.cancelRecording()
            return ["ok": true]
        case ("AlphaVoiceCloud", "transcribeLocalRecording"):
            let recId = (options["recordingId"] as? String) ?? ""
            let text = await OnDeviceVoiceEngine.shared.transcribeLocalRecording(recordingId: recId)
            return ["text": text]
        case ("AlphaVoiceCloud", "transcribeSavedNote"),
             ("AlphaVoiceCloud", "transcribeVoicemail"),
             ("AlphaVoiceCloud", "cancelVoicemailTranscription"):
            return ["text": ""]

        case ("AppleFoundationModel", "isAvailable"):
            let info = OnDeviceIntelligence.modelAvailability()
            return [
                "available": info.available,
                "engine": info.engine,
                "modelId": info.modelId,
            ]
        case ("AppleFoundationModel", "generate"):
            let systemPrompt = (options["systemPrompt"] as? String) ?? ""
            let prompt = (options["prompt"] as? String) ?? ""
            let maxTokens = options["maxTokens"] as? Int
            let temperature = options["temperature"] as? Double
            let res = await OnDeviceIntelligence.streamModelCompletion(
                systemPrompt: systemPrompt,
                prompt: prompt,
                maxTokens: maxTokens,
                temperature: temperature,
                onDelta: { _, _ in }
            )
            return [
                "text": res.text,
                "engine": res.engine,
                "available": res.available,
                "finishReason": res.finishReason,
            ]
        case ("AppleFoundationModel", "generateStream"):
            let streamId = (options["id"] as? String) ?? UUID().uuidString
            let systemPrompt = (options["systemPrompt"] as? String) ?? ""
            let prompt = (options["prompt"] as? String) ?? ""
            let maxTokens = options["maxTokens"] as? Int
            let temperature = options["temperature"] as? Double
            startFoundationModelStream(
                streamId: streamId,
                systemPrompt: systemPrompt,
                prompt: prompt,
                maxTokens: maxTokens,
                temperature: temperature
            )
            return ["id": streamId, "started": true]
        case ("AppleFoundationModel", "abort"):
            if let streamId = options["id"] as? String {
                activeModelTasks.removeValue(forKey: streamId)?.cancel()
            }
            return ["aborted": true]
        case ("AppleFoundationModel", "embed"):
            let text = (options["text"] as? String) ?? ""
            return ["vector": OnDeviceIntelligence.embedText(text)]

        case ("ElizaAgent", "getHostConfig"):
            let cfg = readRemoteHostConfig()
            return [
                "mode": cfg.mode,
                "remoteUrl": cfg.remoteUrl,
                "hasToken": !cfg.token.isEmpty,
            ]
        case ("ElizaAgent", "setHostConfig"):
            let mode = (options["mode"] as? String) ?? "on-device"
            let remoteUrl = options["remoteUrl"] as? String
            let token = options["token"] as? String
            return writeRemoteHostConfig(mode: mode, remoteUrl: remoteUrl, token: token)
        case ("ElizaAgent", "testHostConnection"):
            let remoteUrl = (options["remoteUrl"] as? String) ?? ""
            let token = options["token"] as? String
            return await testRemoteHostConnection(remoteUrl: remoteUrl, token: token)
        case ("ElizaAgent", "getStatus"),
             ("ElizaAgent", "start"),
             ("ElizaAgent", "restart"):
            return [
                "available": true,
                "state": "running",
                "epoch": 1,
                "requestBodyLimit": 2_097_152,
            ]
        case ("ElizaAgent", "stop"):
            return [
                "available": true,
                "state": "stopped",
                "epoch": 1,
                "requestBodyLimit": 2_097_152,
            ]
        case ("ElizaAgent", "request"):
            let path = (options["path"] as? String) ?? "/api/health"
            let httpMethod = (options["method"] as? String) ?? "GET"
            return await forwardRemoteAgentRequest(method: httpMethod, path: path, options: options)
        case ("ElizaAgent", "requestStream"):
            let streamId = (options["id"] as? String) ?? UUID().uuidString
            let httpMethod = (options["method"] as? String) ?? "POST"
            let path = (options["path"] as? String) ?? "/api/conversations/ios-conv-default/messages/stream"
            startRemoteAgentStream(streamId: streamId, method: httpMethod, path: path, options: options)
            return ["id": streamId]
        case ("ElizaAgent", "subscribeEvents"):
            return ["id": (options["id"] as? String) ?? UUID().uuidString]
        case ("ElizaAgent", "abort"):
            if let streamId = options["id"] as? String {
                activeStreams.remove(streamId)
                activeRemoteStreamTasks.removeValue(forKey: streamId)?.cancel()
            }
            return ["aborted": true]
        case ("ElizaAgent", "unsubscribeEvents"):
            return ["aborted": true]
        case ("ElizaAgent", "reviewRecovery"), ("ElizaAgent", "archiveRecovery"):
            return ["kind": "unavailable"]

        default:
            return ["ok": true, "plugin": plugin, "method": method, "platform": "ios"]
        }
    }
}
