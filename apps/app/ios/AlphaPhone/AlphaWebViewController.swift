import Foundation
import OSLog
import Photos
import PhotosUI
import SafariServices
import UIKit
import UniformTypeIdentifiers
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

    private struct LocalMessage {
        let id: String
        let role: String
        let text: String
        let timestamp: Int
        let clientMessageId: String?
    }

    private struct LocalConversation {
        let id: String
        let roomId: String
        var title: String
        var messages: [LocalMessage]
    }

    private var listeners: [String: ListenerBinding] = [:]
    private var conversations: [String: LocalConversation] = [:]
    private var conversationOrder: [String] = []
    private var activeStreams: Set<String> = []
    private var lastProgressEmitAt: TimeInterval = 0
    private var lastRecordEmitAt: TimeInterval = 0
    private var cachedOverview: (screenshotsOnly: Bool, overview: ScreenshotLibraryOverview, fetchedAt: TimeInterval)?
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
                "setCameraVolumeShutter",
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
        })();
        """
    }

    func scrollViewDidScroll(_ scrollView: UIScrollView) {
        if scrollView.contentOffset != .zero {
            scrollView.contentOffset = .zero
        }
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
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

    private func ensureConversation(id requestedId: String? = nil, title: String = "Ask Alpha") -> LocalConversation {
        if let requestedId, let existing = conversations[requestedId] {
            return existing
        }
        let cid = requestedId ?? "ios-conv-\(UUID().uuidString.prefix(8).lowercased())"
        let conv = LocalConversation(id: cid, roomId: "ios-room-\(cid)", title: title, messages: [])
        conversations[cid] = conv
        if !conversationOrder.contains(cid) {
            conversationOrder.insert(cid, at: 0)
        }
        return conv
    }

    private func detectNavigationIntent(userText: String, bodyDict: [String: Any]) -> (viewId: String, label: String, actionResult: [String: Any])? {
        let voiceUi = bodyDict["voiceUi"] as? [String: Any]
        guard let clientId = (bodyDict["viewClientId"] as? String)
            ?? (voiceUi?["uiClientId"] as? String),
              !clientId.isEmpty else {
            return nil
        }
        let allowedRaw = (voiceUi?["uiViews"] as? [String]) ?? []
        let allowed = Set(allowedRaw.map { $0.lowercased() })

        let lower = userText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !lower.isEmpty, lower.count <= 80 else { return nil }
        let hasNavVerb = lower.contains("open ") || lower.contains("go to ") || lower.contains("go ")
            || lower.contains("show ") || lower.contains("take me ") || lower.contains("switch to ")
            || lower.contains("back home") || lower == "home" || lower == "notes" || lower == "photos"
            || lower == "settings" || lower == "calendar" || lower == "browser" || lower == "maps"
        guard hasNavVerb else { return nil }

        let targets: [(viewId: String, label: String, keywords: [String])] = [
            ("home", "Home", ["go home", "back home", "home screen", "go to home", "open home", "take me home"]),
            ("notes", "Notes", ["notes", "note"]),
            ("photos", "Photos", ["photos", "photo graph", "screenshots", "gallery"]),
            ("browser", "Browser", ["browser", "safari", "web"]),
            ("calendar", "Calendar", ["calendar", "schedule"]),
            ("reminders", "Reminders", ["reminders", "reminder", "to-do", "todo"]),
            ("clock", "Clock", ["clock", "timer", "alarm"]),
            ("maps", "Maps", ["maps", "map"]),
            ("settings", "Settings", ["settings", "preferences"]),
            ("messages", "Messages", ["messages", "texts"]),
            ("inbox", "Inbox", ["inbox", "email", "mail"]),
            ("files", "Files", ["files", "documents"]),
            ("workflows", "Workflows", ["workflows", "automations"]),
            ("wallet", "Wallet", ["wallet"]),
            ("camera", "Camera", ["camera"]),
            ("contacts", "Contacts", ["contacts"]),
        ]

        var matched: (viewId: String, label: String)?
        if lower == "home" {
            matched = ("home", "Home")
        } else {
            for target in targets {
                if target.keywords.contains(where: { lower.contains($0) }) {
                    matched = (target.viewId, target.label)
                    break
                }
            }
        }
        guard let matched else { return nil }
        if !allowed.isEmpty && !allowed.contains(matched.viewId) {
            return nil
        }

        let actionResult: [String: Any] = [
            "action": "VIEWS",
            "data": [
                "values": [
                    "navigationBinding": [
                        "requestId": "ios-nav-\(UUID().uuidString.prefix(8).lowercased())",
                        "clientId": clientId,
                        "viewId": matched.viewId,
                        "viewType": "gui",
                        "installationId": "alpha-ios-1",
                    ],
                ],
            ],
        ]
        return (matched.viewId, matched.label, actionResult)
    }

    private func activeTabContextSummary(for question: String) -> String? {
        guard let tab = SafariBridgeStore.loadActiveTab() else { return nil }
        let lower = question.lowercased()
        let mentionsTab = lower.contains("page") || lower.contains("tab") || lower.contains("safari")
            || lower.contains("fee") || lower.contains("listing") || lower.contains("site")
            || lower.contains("this") || lower.contains("bs")
        guard mentionsTab else { return nil }
        return "Title: \(tab.title)\nURL: \(tab.url)\nExtract:\n\(String(tab.text.prefix(1800)))"
    }

    private func answerOnDevice(question: String, history: [ChatHistoryTurn] = [], body: [String: Any]) async -> String {
        let trimmed = question.trimmingCharacters(in: .whitespacesAndNewlines)
        let tabSummary = activeTabContextSummary(for: trimmed)
        let reply = await OnDeviceIntelligence.streamAssistantReply(
            userMessage: trimmed.isEmpty ? "Summarize my saved places, receipts, and Safari memory." : trimmed,
            history: history,
            activeTabSummary: tabSummary,
            database: .shared,
            onDelta: { _, _ in }
        )
        return reply.fullText
    }

    private func handleLocalAgentRequest(method: String, path: String, options: [String: Any]) async -> [String: Any] {
        let components = URLComponents(string: "http://alpha.local\(path)")
        let cleanPath = components?.path ?? path
        let queryItems = components?.queryItems ?? []
        let queryDict = Dictionary(uniqueKeysWithValues: queryItems.compactMap { item -> (String, String)? in
            guard let val = item.value else { return nil }
            return (item.name, val)
        })
        let bodyDict = (options["body"] as? [String: Any]) ?? [:]

        switch (method.uppercased(), cleanPath) {
        case ("GET", "/api/health"):
            return ["status": 200, "data": ["ready": true, "status": "ok"]]

        case ("GET", "/api/status"):
            return [
                "status": 200,
                "data": [
                    "ready": true,
                    "state": "running",
                    "serverInstanceId": "alpha-ios-ondevice-1",
                    "agentName": "Alpha",
                    "engine": OnDeviceIntelligence.activeEngineLabel,
                ],
            ]

        case ("GET", "/api/auth/me"):
            return [
                "status": 200,
                "data": [
                    "identity": ["kind": "owner", "id": "alpha-ios-owner"],
                    "access": ["role": "OWNER", "mode": "local"],
                ],
            ]

        case ("GET", "/api/client-devices/capabilities"):
            return [
                "status": 200,
                "data": [
                    "protocol": 1,
                    "agentId": "alpha-ios-owner",
                    "identityId": "alpha-ios-owner",
                ],
            ]

        case ("GET", "/api/conversations"):
            let list = conversationOrder.compactMap { id -> [String: Any]? in
                guard let c = conversations[id] else { return nil }
                return ["id": c.id, "roomId": c.roomId, "title": c.title]
            }
            return ["status": 200, "data": ["conversations": list]]

        case ("POST", "/api/conversations"):
            let title = (bodyDict["title"] as? String) ?? "Ask Alpha"
            let conv = ensureConversation(title: title)
            return [
                "status": 200,
                "data": [
                    "conversation": ["id": conv.id, "roomId": conv.roomId, "title": conv.title],
                ],
            ]

        case ("GET", "/api/conversations/messages/search"):
            let q = (queryDict["q"] ?? "").lowercased()
            var results: [[String: Any]] = []
            for cid in conversationOrder {
                guard let conv = conversations[cid] else { continue }
                for msg in conv.messages where q.isEmpty || msg.text.lowercased().contains(q) {
                    results.append([
                        "conversationId": conv.id,
                        "roomId": conv.roomId,
                        "messageId": msg.id,
                        "role": msg.role,
                        "text": msg.text,
                    ])
                }
            }
            return ["status": 200, "data": ["results": results]]

        case ("GET", "/api/alpha/memory/search"):
            let q = queryDict["q"] ?? queryDict["query"] ?? ""
            let limit = Int(queryDict["limit"] ?? "") ?? 20
            let records = (try? await MemoryGraphDatabase.shared.search(query: q, limit: limit)) ?? []
            return ["status": 200, "data": ["records": records.map { serializeMemoryRecord($0) }]]

        case ("POST", "/api/alpha/memory/records"):
            return ["status": 200, "data": ["ok": true]]

        case ("GET", "/api/approvals"):
            return ["status": 200, "data": ["approvals": [], "proposals": []]]

        case ("GET", "/api/notifications"):
            return ["status": 200, "data": ["notifications": []]]

        case ("GET", "/api/workflow/workflows"):
            return ["status": 200, "data": ["workflows": []]]

        case ("GET", "/api/alpha/clock"):
            return ["status": 200, "data": ["alarms": [], "timers": []]]

        case ("GET", "/api/alpha/reminders"):
            return ["status": 200, "data": ["reminders": []]]

        case ("GET", "/api/notes/state"):
            return ["status": 200, "data": ["notes": []]]

        case ("POST", "/api/views/interact-claim"):
            return [
                "status": 200,
                "data": [
                    "claimId": "ios-claim-\(UUID().uuidString.prefix(10).lowercased())",
                ],
            ]

        case ("POST", "/api/views/interact-complete"):
            return ["status": 200, "data": ["ok": true]]

        case ("GET", "/api/calendar/events"):
            return ["status": 200, "data": ["events": []]]

        default:
            if cleanPath.hasPrefix("/api/conversations/"), cleanPath.hasSuffix("/messages") {
                let middle = cleanPath
                    .dropFirst("/api/conversations/".count)
                    .dropLast("/messages".count)
                let cid = String(middle).removingPercentEncoding ?? String(middle)
                if method.uppercased() == "GET" {
                    let conv = ensureConversation(id: cid)
                    let wireMessages: [[String: Any]] = conv.messages.map { m in
                        var row: [String: Any] = [
                            "id": m.id,
                            "role": m.role,
                            "text": m.text,
                            "timestamp": m.timestamp,
                        ]
                        if let cmid = m.clientMessageId {
                            row["clientMessageId"] = cmid
                        }
                        return row
                    }
                    return ["status": 200, "data": ["messages": wireMessages, "hasMore": false]]
                } else if method.uppercased() == "POST" {
                    let userText = (bodyDict["text"] as? String) ?? ""
                    let clientMessageId = bodyDict["clientMessageId"] as? String
                    var conv = ensureConversation(id: cid)
                    let nav = detectNavigationIntent(userText: userText, bodyDict: bodyDict)
                    let answerText: String
                    let actionResults: [[String: Any]]
                    if let nav {
                        answerText = nav.viewId == "home" ? "Going Home." : "Opening \(nav.label)."
                        actionResults = [nav.actionResult]
                    } else {
                        let history = conv.messages.suffix(8).map { ChatHistoryTurn(role: $0.role, text: $0.text) }
                        answerText = await answerOnDevice(question: userText, history: history, body: bodyDict)
                        actionResults = []
                    }
                    let nowMs = Int(Date().timeIntervalSince1970 * 1000)
                    let userMsgId = "msg-u-\(UUID().uuidString.prefix(8).lowercased())"
                    let assistantMsgId = "msg-a-\(UUID().uuidString.prefix(8).lowercased())"
                    conv.messages.append(LocalMessage(id: userMsgId, role: "user", text: userText, timestamp: nowMs, clientMessageId: clientMessageId))
                    conv.messages.append(LocalMessage(id: assistantMsgId, role: "assistant", text: answerText, timestamp: nowMs + 1, clientMessageId: nil))
                    conversations[cid] = conv
                    return [
                        "status": 200,
                        "data": [
                            "text": answerText,
                            "agentName": "Alpha",
                            "messageId": assistantMsgId,
                            "userMessageId": userMsgId,
                            "actionResults": actionResults,
                        ],
                    ]
                }
            }
            if cleanPath.hasPrefix("/api/approvals/") && cleanPath.hasSuffix("/claim") {
                return ["status": 200, "data": ["claim": "granted", "state": "granted"]]
            }
            if cleanPath.hasPrefix("/api/approvals/") && cleanPath.hasSuffix("/resolve") {
                return ["status": 200, "data": ["ok": true]]
            }
            return ["status": 200, "data": ["ok": true]]
        }
    }

    private func emitSSEObject(streamId: String, payload: [String: Any]) {
        guard JSONSerialization.isValidJSONObject(payload),
              let data = try? JSONSerialization.data(withJSONObject: payload),
              let json = String(data: data, encoding: .utf8) else {
            return
        }
        let ssePayload = "data: \(json)\n\n"
        let base64 = Data(ssePayload.utf8).base64EncodedString()
        emitEvent(plugin: "ElizaAgent", event: "streamData", payload: [
            "id": streamId,
            "kind": "chunk",
            "dataBase64": base64,
        ])
    }

    private func startLocalAgentStream(streamId: String, path: String, options: [String: Any]) {
        activeStreams.insert(streamId)
        let bodyDict = (options["body"] as? [String: Any]) ?? [:]
        Task { @MainActor in
            let userText = (bodyDict["text"] as? String) ?? ""
            let clientMessageId = bodyDict["clientMessageId"] as? String

            let components = URLComponents(string: "http://alpha.local\(path)")
            let cleanPath = components?.path ?? path
            var cid = "ios-conv-default"
            if cleanPath.hasPrefix("/api/conversations/"), cleanPath.hasSuffix("/messages/stream") {
                let middle = cleanPath
                    .dropFirst("/api/conversations/".count)
                    .dropLast("/messages/stream".count)
                cid = String(middle).removingPercentEncoding ?? String(middle)
            }

            var conv = ensureConversation(id: cid)
            let nav = detectNavigationIntent(userText: userText, bodyDict: bodyDict)

            emitEvent(plugin: "ElizaAgent", event: "streamData", payload: [
                "id": streamId,
                "kind": "head",
                "status": 200,
                "headers": ["content-type": "text/event-stream"],
            ])

            let finalText: String
            let engineUsed: String
            let actionResults: [[String: Any]]
            if let nav {
                finalText = nav.viewId == "home" ? "Going Home." : "Opening \(nav.label)."
                engineUsed = OnDeviceIntelligence.activeEngineLabel
                actionResults = [nav.actionResult]
                emitSSEObject(streamId: streamId, payload: [
                    "type": "token",
                    "text": finalText,
                    "fullText": finalText,
                ])
            } else {
                let history = conv.messages.suffix(8).map { ChatHistoryTurn(role: $0.role, text: $0.text) }
                let tabSummary = activeTabContextSummary(for: userText)
                let reply = await OnDeviceIntelligence.streamAssistantReply(
                    userMessage: userText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        ? "Summarize my saved places, receipts, and Safari memory."
                        : userText,
                    history: history,
                    activeTabSummary: tabSummary,
                    database: .shared,
                    onDelta: { [weak self] delta, fullText in
                        await MainActor.run { [weak self] in
                            guard let self, self.activeStreams.contains(streamId) else { return }
                            self.emitSSEObject(streamId: streamId, payload: [
                                "type": "token",
                                "text": delta,
                                "fullText": fullText,
                            ])
                        }
                    }
                )
                finalText = reply.fullText
                engineUsed = reply.engineUsed
                actionResults = []
            }

            guard activeStreams.contains(streamId) else { return }

            let nowMs = Int(Date().timeIntervalSince1970 * 1000)
            let userMsgId = "msg-u-\(UUID().uuidString.prefix(8).lowercased())"
            let assistantMsgId = "msg-a-\(UUID().uuidString.prefix(8).lowercased())"
            conv = ensureConversation(id: cid)
            conv.messages.append(LocalMessage(id: userMsgId, role: "user", text: userText, timestamp: nowMs, clientMessageId: clientMessageId))
            conv.messages.append(LocalMessage(id: assistantMsgId, role: "assistant", text: finalText, timestamp: nowMs + 1, clientMessageId: nil))
            conversations[cid] = conv

            emitSSEObject(streamId: streamId, payload: [
                "type": "done",
                "fullText": finalText,
                "messageId": assistantMsgId,
                "userMessageId": userMsgId,
                "agentName": "Alpha",
                "engine": engineUsed,
                "actionResults": actionResults,
            ])

            activeStreams.remove(streamId)
            emitEvent(plugin: "ElizaAgent", event: "streamEnd", payload: [
                "id": streamId,
                "kind": "end",
            ])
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
             ("AlphaDevice", "setCameraVolumeShutter"):
            return ["ok": true]
        case ("AlphaDevice", "textAsk"):
            return ["ticket": 1]
        case ("AlphaDevice", "closeTextAsk"):
            return ["closed": true]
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
            return await handleLocalAgentRequest(method: httpMethod, path: path, options: options)
        case ("ElizaAgent", "requestStream"):
            let streamId = (options["id"] as? String) ?? UUID().uuidString
            let path = (options["path"] as? String) ?? "/api/conversations/ios-conv-default/messages/stream"
            startLocalAgentStream(streamId: streamId, path: path, options: options)
            return ["id": streamId]
        case ("ElizaAgent", "subscribeEvents"):
            return ["id": (options["id"] as? String) ?? UUID().uuidString]
        case ("ElizaAgent", "abort"):
            if let streamId = options["id"] as? String {
                activeStreams.remove(streamId)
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
