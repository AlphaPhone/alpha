import AppKit
import ApplicationServices
import Combine
import CoreGraphics
import Foundation

/// Live macOS Desktop Computer Use permission status and one-click System Settings deep links.
@MainActor
public final class MacPermissionsManager: ObservableObject {
    public static let accessibilitySettingsURL = URL(
        string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility"
    )!
    public static let screenRecordingSettingsURL = URL(
        string: "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture"
    )!

    @Published public private(set) var accessibilityGranted: Bool = false
    @Published public private(set) var screenRecordingGranted: Bool = false

    private var activationObserver: NSObjectProtocol?

    public var allGranted: Bool {
        accessibilityGranted && screenRecordingGranted
    }

    public var summaryLabel: String {
        if allGranted {
            return "Computer Use Ready"
        }
        if !accessibilityGranted && !screenRecordingGranted {
            return "2 Permissions Needed"
        }
        return "1 Permission Needed"
    }

    public init() {
        refresh()
        activationObserver = NotificationCenter.default.addObserver(
            forName: NSApplication.didBecomeActiveNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.refresh()
            }
        }
    }

    deinit {
        if let observer = activationObserver {
            NotificationCenter.default.removeObserver(observer)
        }
    }

    /// Re-query live macOS Accessibility (`AXIsProcessTrusted`) and Screen Recording (`CGPreflightScreenCaptureAccess`) status.
    public func refresh() {
        accessibilityGranted = AXIsProcessTrusted()
        screenRecordingGranted = CGPreflightScreenCaptureAccess()
    }

    /// Prompt macOS Accessibility permission dialog and refresh live status.
    @discardableResult
    public func requestAccessibility() -> Bool {
        let promptKey = "AXTrustedCheckOptionPrompt" as CFString
        let options = [promptKey: kCFBooleanTrue!] as CFDictionary
        let trusted = AXIsProcessTrustedWithOptions(options)
        accessibilityGranted = trusted
        if !trusted {
            openAccessibilitySettings()
        }
        return trusted
    }

    /// Prompt macOS Screen Recording permission dialog and refresh live status.
    @discardableResult
    public func requestScreenRecording() -> Bool {
        let granted = CGRequestScreenCaptureAccess()
        screenRecordingGranted = granted
        if !granted {
            openScreenRecordingSettings()
        }
        return granted
    }

    /// Open System Settings -> Privacy & Security -> Accessibility.
    public func openAccessibilitySettings() {
        NSWorkspace.shared.open(Self.accessibilitySettingsURL)
    }

    /// Open System Settings -> Privacy & Security -> Screen & System Audio Recording.
    public func openScreenRecordingSettings() {
        NSWorkspace.shared.open(Self.screenRecordingSettingsURL)
    }
}
