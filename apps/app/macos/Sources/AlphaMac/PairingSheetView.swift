import AlphaMacCore
import AppKit
import SwiftUI

/// Live CoreImage QR pairing sheet for connecting `AlphaPhone` iOS over Tailscale or local LAN.
struct PairingSheetView: View {
    @ObservedObject var controller: AlphaMacController
    @Environment(\.dismiss) private var dismiss
    @State private var revealToken = false
    @State private var copiedFeedback: String?

    var body: some View {
        VStack(spacing: 16) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Pair AlphaPhone iOS")
                        .font(.title3.weight(.semibold))
                    Text("Scan this QR code from AlphaPhone Settings → Remote Host")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Button("Done") { dismiss() }
                    .keyboardShortcut(.cancelAction)
            }

            // QR Code Card
            VStack(spacing: 12) {
                if let qrImage = controller.qrImage {
                    Image(nsImage: qrImage)
                        .interpolation(.none)
                        .resizable()
                        .scaledToFit()
                        .frame(width: 220, height: 220)
                        .padding(14)
                        .background(Color.white)
                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .shadow(color: .black.opacity(0.08), radius: 8, y: 2)
                } else {
                    ContentUnavailableView("QR Unavailable", systemImage: "qrcode")
                        .frame(width: 220, height: 220)
                }

                HStack(spacing: 8) {
                    Circle()
                        .fill(controller.proxyRunning ? Color.green : Color.orange)
                        .frame(width: 8, height: 8)
                    Text(controller.proxyRunning ? "Proxy listening on :\(controller.proxyPort)" : "Proxy offline")
                        .font(.caption.weight(.medium))
                    Text("•")
                        .foregroundStyle(.secondary)
                    Label(
                        controller.detectedAddress.kind.displayLabel + (controller.detectedAddress.interfaceName.map { " (\($0))" } ?? ""),
                        systemImage: controller.detectedAddress.kind == .tailscale ? "network.badge.shield.half.filled" : "wifi"
                    )
                    .font(.caption)
                    .foregroundStyle(.secondary)
                }
            }

            if let error = controller.proxyError {
                Text(error)
                    .font(.caption)
                    .foregroundStyle(.red)
                    .multilineTextAlignment(.center)
            }

            // Endpoint + Token fields
            VStack(alignment: .leading, spacing: 10) {
                LabeledContent("Endpoint") {
                    HStack(spacing: 6) {
                        Text(controller.pairingPayload.url)
                            .font(.system(.caption, design: .monospaced))
                            .textSelection(.enabled)
                        Button {
                            copyToClipboard(controller.pairingPayload.url, label: "Endpoint copied")
                        } label: {
                            Image(systemName: "doc.on.doc")
                        }
                        .buttonStyle(.borderless)
                        .help("Copy endpoint URL")
                    }
                }

                LabeledContent("Bearer Token") {
                    HStack(spacing: 6) {
                        Text(revealToken ? controller.pairingPayload.token : String(repeating: "•", count: 24))
                            .font(.system(.caption, design: .monospaced))
                            .lineLimit(1)
                            .truncationMode(.middle)
                            .textSelection(.enabled)
                        Button {
                            revealToken.toggle()
                        } label: {
                            Image(systemName: revealToken ? "eye.slash" : "eye")
                        }
                        .buttonStyle(.borderless)
                        .help(revealToken ? "Hide token" : "Reveal token")

                        Button {
                            copyToClipboard(controller.pairingPayload.token, label: "Token copied")
                        } label: {
                            Image(systemName: "doc.on.doc")
                        }
                        .buttonStyle(.borderless)
                        .help("Copy bearer token")
                    }
                }
            }
            .padding(12)
            .background(Color(nsColor: .controlBackgroundColor))
            .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))

            HStack {
                Button {
                    controller.rotatePairingToken()
                    copiedFeedback = "Token rotated"
                } label: {
                    Label("Rotate Token", systemImage: "arrow.triangle.2.circlepath")
                }

                Button {
                    controller.refreshPairingInfo()
                    copiedFeedback = "Address refreshed"
                } label: {
                    Label("Refresh IP", systemImage: "arrow.clockwise")
                }

                Spacer()

                if let copiedFeedback {
                    Text(copiedFeedback)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }

                if let pairURL = controller.pairingPayload.toURLString() {
                    Button {
                        copyToClipboard(pairURL, label: "Pairing link copied")
                    } label: {
                        Label("Copy Pair Link", systemImage: "link")
                    }
                    .buttonStyle(.borderedProminent)
                }
            }
        }
        .padding(20)
        .frame(width: 440)
        .onAppear {
            controller.refreshPairingInfo()
            controller.startPairingProxy()
        }
    }

    private func copyToClipboard(_ value: String, label: String) {
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.setString(value, forType: .string)
        copiedFeedback = label
    }
}
