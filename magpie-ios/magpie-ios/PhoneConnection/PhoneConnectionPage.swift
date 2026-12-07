#if os(iOS)
import SwiftUI

struct PhoneConnectionPage: View {
    @Environment(\.magpieTheme) private var theme
    @ObservedObject var workspace: PhoneWorkspace
    @State private var showsScanner = false
    @State private var scannedLink: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            MagpieCard {
                VStack(alignment: .leading, spacing: 8) {
                    if workspace.isScripted {
                        MagpieMessage(title: String(localized: "Sample mode does not connect to a Mac"),
                                      message: String(localized: "This run shows scripted Codex sessions only. Pairing, usage and Manual HTTPS are off, and nothing is read from or sent to your Mac."),
                                      icon: "testtube.2")
                            .accessibilityIdentifier("phone-fixture")
                    } else if workspace.status == .restoring {
                        ProgressView("Restoring connection…")
                            .accessibilityIdentifier("phone-restoring")
                    } else if workspace.status == .connecting {
                        ProgressView("Connecting to Mac…")
                            .accessibilityIdentifier("phone-connecting")
                    } else {
                        Label(statusTitle, systemImage: statusIcon)
                            .font(.headline)
                            .accessibilityIdentifier(statusIdentifier)
                    }
                    if let name = workspace.host?.displayName ?? workspace.lastHostName {
                        Text(name)
                            .font(.body)
                            .privacySensitive()
                            .accessibilityIdentifier("phone-mac-name")
                    }
                    if workspace.status == .unpaired {
                        Text("Open Connect Phone in Magpie on your Mac and generate a pairing code.")
                            .font(.subheadline)
                            .foregroundStyle(theme.muted)
                    } else if workspace.status == .authorizationExpired {
                        // Only a new code helps. The old identity is not offered for reconnecting.
                        Text("This Mac no longer authorizes this device. Scan a new pairing code to continue.")
                            .font(.subheadline)
                            .foregroundStyle(theme.muted)
                            .accessibilityIdentifier("phone-revoked")
                    }
                    if let failure = workspace.failure {
                        Text(message(for: failure))
                            .font(.subheadline)
                            .foregroundStyle(theme.muted)
                            .accessibilityIdentifier("phone-error")
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(16)
            }
            actions
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .sheet(isPresented: $showsScanner, onDismiss: {
            workspace.finishScan(scannedLink)
            scannedLink = nil
        }) {
            PhoneQRScannerSheet(onCancel: { showsScanner = false }) { link in
                guard showsScanner else { return }
                scannedLink = link
                showsScanner = false
            }
        }
    }

    @ViewBuilder
    private var actions: some View {
        if workspace.isScripted {
            EmptyView()
        } else {
            statusActions
        }
    }

    @ViewBuilder
    private var statusActions: some View {
        switch workspace.status {
        case .unpaired, .authorizationExpired:
            pairingActions
        case .connected:
            Button(action: workspace.readHost) {
                Label("Refresh Mac Name", systemImage: "arrow.clockwise")
            }
            .frame(minHeight: 44)
            .disabled(workspace.isReading)
            .accessibilityIdentifier("phone-read")
        case .disconnected:
            Button(action: workspace.reconnect) {
                Label("Reconnect", systemImage: "arrow.clockwise")
            }
            .frame(minHeight: 44)
            .disabled(workspace.isScanning)
            .accessibilityIdentifier("phone-reconnect")

            pairingActions
        case .connecting, .restoring:
            EmptyView()
        }
    }

    private var pairingActions: some View {
        VStack(alignment: .leading, spacing: 16) {
            Button {
                if workspace.beginScan() { showsScanner = true }
            } label: {
                Label(workspace.status == .unpaired ? "Scan Pairing Code" : "Scan Again", systemImage: "qrcode.viewfinder")
                    .foregroundStyle(theme.background)
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.large)
            .accessibilityIdentifier("phone-scan")

            PasteButton(payloadType: String.self) { items in
                guard let link = items.first else { return }
                workspace.pair(using: link)
            }
            .labelStyle(.titleAndIcon)
            .controlSize(.large)
            .accessibilityLabel("Paste Pairing Link")
            .accessibilityIdentifier("phone-paste")
        }
        .disabled(!workspace.canScan)
    }

    private var statusTitle: LocalizedStringKey {
        switch workspace.status {
        case .restoring: "Restoring connection…"
        case .unpaired: "Phone Not Paired"
        case .connecting: "Connecting to Mac…"
        case .connected: "Mac Connected"
        case .disconnected: "Mac Disconnected"
        case .authorizationExpired: "Pair Again"
        }
    }

    private var statusIcon: String {
        switch workspace.status {
        case .restoring: "arrow.triangle.2.circlepath"
        case .unpaired: "iphone"
        case .connecting: "link"
        case .connected: "checkmark.circle"
        case .disconnected: "wifi.slash"
        case .authorizationExpired: "lock"
        }
    }

    private var statusIdentifier: String {
        switch workspace.status {
        case .restoring: "phone-restoring"
        case .unpaired: "phone-unpaired"
        case .connecting: "phone-connecting"
        case .connected: "phone-connected"
        case .disconnected: "phone-disconnected"
        case .authorizationExpired: "phone-authorization-expired"
        }
    }

    private func message(for error: PhoneConnectionError) -> LocalizedStringKey {
        switch error {
        case .invalidLink: "This Magpie pairing link is invalid."
        case .tlsRequired: "This build requires a secure relay address."
        case .invalidPairing: "This pairing code expired or was already used. Generate a new code on your Mac."
        case .unreachable: "Can’t reach the Mac through the relay. Check your connection and allow Local Network access for a local relay."
        case .invalidChannel: "Couldn’t verify the protected connection to your Mac."
        case .invalidResponse: "Your Mac returned an invalid reply."
        case .notAuthorized: "Your Mac removed this phone’s authorization."
        case .deviceLimit: "Your Mac has reached its paired device limit."
        case .requestTooLarge: "This request is too large for the relay."
        case .requestTimedOut: "The Mac didn’t reply in time. Try again."
        case .secureStorage: "Couldn’t access this phone’s pairing in Keychain."
        }
    }
}
#endif
