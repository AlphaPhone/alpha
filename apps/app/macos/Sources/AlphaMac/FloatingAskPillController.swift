import AlphaMacCore
import AppKit
import SwiftUI

/// Always-on-top floating `NSPanel` (`level = .floating`, `.canJoinAllSpaces`) for the
/// Ask Alpha quick-prompt pill toggled via `⌥Space`.
@MainActor
final class FloatingAskPillController: NSObject, NSWindowDelegate {
    private let panel: NSPanel
    private let viewModel: FloatingAskPillViewModel
    private let onVisibilityChange: (Bool) -> Void

    init(
        daemon: AgentDaemonManager,
        onOpenMainWindow: @escaping () -> Void,
        onVisibilityChange: @escaping (Bool) -> Void
    ) {
        self.viewModel = FloatingAskPillViewModel(daemon: daemon)
        self.onVisibilityChange = onVisibilityChange

        let panel = FloatingAskPanel(
            contentRect: NSRect(x: 0, y: 0, width: 560, height: 84),
            styleMask: [.nonactivatingPanel, .borderless, .fullSizeContentView],
            backing: .buffered,
            defer: false
        )
        panel.level = .floating
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .transient]
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.hasShadow = true
        panel.isMovableByWindowBackground = true
        panel.hidesOnDeactivate = false
        self.panel = panel

        super.init()
        panel.delegate = self

        let contentView = FloatingAskPillView(
            viewModel: viewModel,
            onDismiss: { [weak self] in self?.hide() },
            onOpenInAlpha: { [weak self] in
                self?.hide()
                onOpenMainWindow()
            },
            onPreferredHeightChange: { [weak self] height in
                self?.resizePanel(height: height)
            }
        )
        let hosting = NSHostingView(rootView: contentView)
        hosting.translatesAutoresizingMaskIntoConstraints = false
        panel.contentView = hosting
    }

    func toggle() {
        if panel.isVisible {
            hide()
        } else {
            show()
        }
    }

    func show() {
        positionNearTopCenter()
        panel.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: false)
        viewModel.focusTrigger += 1
        onVisibilityChange(true)
    }

    func hide() {
        panel.orderOut(nil)
        onVisibilityChange(false)
    }

    func windowDidResignKey(_ notification: Notification) {
        // Keep visible if user is reading a response, hide automatically if empty idle pill.
        if viewModel.prompt.isEmpty && viewModel.replyText.isEmpty && !viewModel.isStreaming {
            hide()
        }
    }

    private func positionNearTopCenter() {
        let screen = NSScreen.main ?? NSScreen.screens.first
        guard let visibleFrame = screen?.visibleFrame else { return }
        let width = panel.frame.width
        let height = panel.frame.height
        let x = visibleFrame.midX - width / 2
        let y = visibleFrame.maxY - height - 110
        panel.setFrameOrigin(NSPoint(x: x, y: max(y, visibleFrame.minY + 40)))
    }

    private func resizePanel(height: CGFloat) {
        let clamped = min(max(height, 74), 380)
        var frame = panel.frame
        let delta = clamped - frame.height
        guard abs(delta) > 1 else { return }
        frame.origin.y -= delta
        frame.size.height = clamped
        panel.setFrame(frame, display: true, animate: true)
    }
}

/// Borderless `NSPanel` subclass that accepts keyboard focus for the Ask Alpha text field.
private final class FloatingAskPanel: NSPanel {
    override var canBecomeKey: Bool { true }
    override var canBecomeMain: Bool { false }
}

@MainActor
final class FloatingAskPillViewModel: ObservableObject {
    @Published var prompt: String = ""
    @Published var replyText: String = ""
    @Published private(set) var progressText = ""
    @Published var errorMessage: String?
    @Published var isStreaming: Bool = false
    @Published var focusTrigger: Int = 0

    let daemon: AgentDaemonManager
    private var activeTask: Task<Void, Never>?

    init(daemon: AgentDaemonManager) {
        self.daemon = daemon
    }

    func submit() {
        let text = prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        activeTask?.cancel()
        errorMessage = nil
        replyText = ""
        progressText = ""
        isStreaming = true

        activeTask = Task { [weak self] in
            guard let self else { return }
            do {
                for try await update in self.daemon.sendQuickPrompt(text) {
                    guard !Task.isCancelled else { return }
                    switch update {
                    case .progress(let line): self.progressText = line
                    case .append(let words): self.replyText += words
                    case .replace(let words), .done(let words): self.replyText = words
                    }
                }
                if self.replyText.isEmpty && !Task.isCancelled {
                    self.replyText = "Sent to Alpha."
                }
            } catch {
                if !Task.isCancelled {
                    self.errorMessage = error.localizedDescription
                }
            }
            guard !Task.isCancelled else { return }
            self.progressText = ""
            self.isStreaming = false
        }
    }

    func cancelStreaming() {
        activeTask?.cancel()
        activeTask = nil
        progressText = ""
        isStreaming = false
    }

    func clear() {
        cancelStreaming()
        prompt = ""
        replyText = ""
        errorMessage = nil
    }
}

struct FloatingAskPillView: View {
    @ObservedObject var viewModel: FloatingAskPillViewModel
    let onDismiss: () -> Void
    let onOpenInAlpha: () -> Void
    let onPreferredHeightChange: (CGFloat) -> Void

    @FocusState private var isInputFocused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                Image(systemName: "sparkles")
                    .font(.title3.weight(.semibold))
                    .foregroundStyle(.tint)

                TextField("Ask Alpha anything… (⌥Space)", text: $viewModel.prompt)
                    .textFieldStyle(.plain)
                    .font(.system(size: 16, weight: .regular))
                    .focused($isInputFocused)
                    .onSubmit {
                        viewModel.submit()
                    }

                if viewModel.isStreaming {
                    ProgressView()
                        .controlSize(.small)
                    Button {
                        viewModel.cancelStreaming()
                    } label: {
                        Image(systemName: "stop.circle.fill")
                            .foregroundStyle(.secondary)
                    }
                    .buttonStyle(.plain)
                    .help("Stop generating")
                } else if !viewModel.prompt.isEmpty {
                    Button {
                        viewModel.submit()
                    } label: {
                        Image(systemName: "arrow.up.circle.fill")
                            .font(.title2)
                            .foregroundStyle(.tint)
                    }
                    .buttonStyle(.plain)
                    .help("Send to Alpha")
                }

                Button("Open in Alpha", action: onOpenInAlpha)
                    .buttonStyle(.bordered)
                    .controlSize(.small)

                Button(action: onDismiss) {
                    Image(systemName: "xmark.circle.fill")
                        .foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
                .keyboardShortcut(.escape, modifiers: [])
                .help("Dismiss (Esc)")
            }

            if let errorMessage = viewModel.errorMessage {
                HStack(spacing: 6) {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .foregroundStyle(.orange)
                    Text(errorMessage)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(3)
                }
                .padding(.top, 2)
            }

            if !viewModel.replyText.isEmpty || !viewModel.progressText.isEmpty {
                Divider()
                ScrollView {
                    Text(viewModel.replyText.isEmpty ? viewModel.progressText : viewModel.replyText)
                        .font(.system(size: 13.5))
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .textSelection(.enabled)
                }
                .frame(maxHeight: 220)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .strokeBorder(Color.primary.opacity(0.14), lineWidth: 1)
        )
        .onChange(of: viewModel.focusTrigger) { _, _ in
            isInputFocused = true
        }
        .onChange(of: viewModel.replyText.isEmpty && viewModel.progressText.isEmpty) { _, _ in
            updateHeight()
        }
        .onChange(of: viewModel.errorMessage != nil) { _, _ in
            updateHeight()
        }
        .onAppear {
            isInputFocused = true
            updateHeight()
        }
    }

    private func updateHeight() {
        if !viewModel.replyText.isEmpty || !viewModel.progressText.isEmpty {
            onPreferredHeightChange(260)
        } else if viewModel.errorMessage != nil {
            onPreferredHeightChange(122)
        } else {
            onPreferredHeightChange(74)
        }
    }
}
