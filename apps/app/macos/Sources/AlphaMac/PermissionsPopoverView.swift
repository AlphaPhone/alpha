import AlphaMacCore
import SwiftUI

/// Compact popover displaying live macOS Accessibility & Screen Recording permissions
/// with one-click request and System Settings deep links.
struct PermissionsPopoverView: View {
    @ObservedObject var permissions: MacPermissionsManager

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text("macOS Computer Use Permissions")
                    .font(.headline)
                Spacer()
                Button {
                    permissions.refresh()
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
                .buttonStyle(.borderless)
                .help("Refresh permission status")
            }

            Text("AlphaMac needs Accessibility and Screen Recording to observe windows and automate desktop actions.")
                .font(.caption)
                .foregroundStyle(.secondary)

            Divider()

            permissionRow(
                title: "Accessibility",
                subtitle: "Required for mouse, keyboard, and window control",
                granted: permissions.accessibilityGranted,
                onRequest: { permissions.requestAccessibility() },
                onOpenSettings: { permissions.openAccessibilitySettings() }
            )

            permissionRow(
                title: "Screen Recording",
                subtitle: "Required for live screen capture and visual context",
                granted: permissions.screenRecordingGranted,
                onRequest: { permissions.requestScreenRecording() },
                onOpenSettings: { permissions.openScreenRecordingSettings() }
            )
        }
        .padding(16)
        .frame(width: 340)
        .onAppear {
            permissions.refresh()
        }
    }

    @ViewBuilder
    private func permissionRow(
        title: String,
        subtitle: String,
        granted: Bool,
        onRequest: @escaping () -> Void,
        onOpenSettings: @escaping () -> Void
    ) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Image(systemName: granted ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                .foregroundStyle(granted ? .green : .orange)
                .font(.title3)

            VStack(alignment: .leading, spacing: 4) {
                HStack {
                    Text(title)
                        .font(.subheadline.weight(.medium))
                    Spacer()
                    Text(granted ? "Granted" : "Required")
                        .font(.caption2.weight(.semibold))
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(granted ? Color.green.opacity(0.15) : Color.orange.opacity(0.15))
                        .foregroundStyle(granted ? .green : .orange)
                        .clipShape(Capsule())
                }
                Text(subtitle)
                    .font(.caption)
                    .foregroundStyle(.secondary)

                if !granted {
                    HStack(spacing: 8) {
                        Button("Request", action: onRequest)
                            .controlSize(.small)
                            .buttonStyle(.borderedProminent)
                        Button("System Settings", action: onOpenSettings)
                            .controlSize(.small)
                            .buttonStyle(.bordered)
                    }
                    .padding(.top, 2)
                }
            }
        }
    }
}

/// Diagnostic ring-buffer log viewer for the supervised `alpha/apps/agent` daemon.
struct DaemonLogsPopoverView: View {
    @ObservedObject var daemon: AgentDaemonManager

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Agent Daemon Diagnostics")
                        .font(.headline)
                    Text("127.0.0.1:\(daemon.configuration.port) • \(daemon.state.label)")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Button("Clear") { daemon.clearLogs() }
                    .controlSize(.small)
                Button("Restart") {
                    Task { await daemon.restart() }
                }
                .controlSize(.small)
                .buttonStyle(.borderedProminent)
            }

            if let nodePath = daemon.resolvedNodePath {
                Text("Node: \(nodePath)")
                    .font(.system(.caption2, design: .monospaced))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .truncationMode(.middle)
            }

            if let policyPath = daemon.resolvedPolicyPath {
                Text("Policy: \(policyPath)")
                    .font(.system(.caption2, design: .monospaced))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .truncationMode(.middle)
            }

            Divider()

            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 3) {
                        if daemon.logs.isEmpty {
                            Text("No log lines captured yet.")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        } else {
                            ForEach(daemon.logs) { entry in
                                Text("[\(entry.stream.rawValue)] \(entry.message)")
                                    .font(.system(size: 11, design: .monospaced))
                                    .foregroundStyle(color(for: entry.stream))
                                    .textSelection(.enabled)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .id(entry.id)
                            }
                        }
                    }
                    .padding(6)
                }
                .frame(height: 240)
                .background(Color(nsColor: .textBackgroundColor))
                .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
                .onChange(of: daemon.logs.count) { _, _ in
                    if let last = daemon.logs.last {
                        proxy.scrollTo(last.id, anchor: .bottom)
                    }
                }
            }
        }
        .padding(14)
        .frame(width: 480)
    }

    private func color(for stream: DaemonLogEntry.StreamKind) -> Color {
        switch stream {
        case .stdout: return .primary
        case .stderr: return .orange
        case .system: return .accentColor
        }
    }
}
