#if os(iOS)
import SwiftUI
import UIKit

/// What the top bar says about the paired Mac. Codex and usage report their own state.
enum HostStatus: Equatable {
    case restoring, unpaired, connecting, online, offline, needsPairing

    var title: String {
        switch self {
        case .restoring: String(localized: "Restoring connection")
        case .unpaired: String(localized: "Connect Mac")
        case .connecting: String(localized: "Connecting")
        case .online: String(localized: "Online")
        case .offline: String(localized: "Disconnected")
        case .needsPairing: String(localized: "Pair again")
        }
    }
}

struct HostChip: Equatable {
    var name: String?
    var status = HostStatus.unpaired

    /// Online only on the current authorized connection after a verified `host.get`.
    @MainActor
    init(_ phone: PhoneWorkspace) {
        switch phone.status {
        case .restoring: self.init(status: .restoring)
        case .unpaired: self.init()
        case .connecting: self.init(name: phone.lastHostName, status: .connecting)
        case .connected: self.init(name: phone.host?.displayName ?? phone.lastHostName, status: .online)
        case .disconnected: self.init(name: phone.lastHostName, status: .offline)
        case .authorizationExpired: self.init(name: phone.lastHostName, status: .needsPairing)
        }
    }

    init(name: String? = nil, status: HostStatus = .unpaired) {
        self.name = name
        self.status = status
    }

    var line: String {
        status == .unpaired || status == .restoring ? status.title : "\(name ?? "Mac") · \(status.title)"
    }

    /// The whole sentence VoiceOver reads for the host button.
    var accessibilityLabel: String {
        switch status {
        case .unpaired: String(localized: "Connect Mac. Opens Connect Phone.")
        case .restoring: String(localized: "Restoring connection. Opens Connect Phone.")
        default: String(localized: "\(name ?? "Mac"), \(status.title). Opens Connect Phone.")
        }
    }
}

/// "Mac name · status ▾". Opens Connect Phone. Wraps under large text instead of clipping.
struct HostButton: View {
    @Environment(\.magpieTheme) private var theme
    @Environment(\.dynamicTypeSize) private var typeSize
    let chip: HostChip
    var compact = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                if compact {
                    Image(systemName: "desktopcomputer")
                        .foregroundStyle(theme.secondary)
                    dot
                } else {
                    dot
                    Text(verbatim: chip.line)
                        .font(.subheadline.weight(.semibold))
                        .multilineTextAlignment(.leading)
                        .fixedSize(horizontal: false, vertical: true)
                        .layoutPriority(1)
                    // Decoration only. At accessibility sizes its width goes to the Mac's name.
                    if !typeSize.isAccessibilitySize {
                        Image(systemName: "chevron.down")
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(theme.muted)
                    }
                }
            }
            .padding(.horizontal, 8)
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(chip.accessibilityLabel)
        .accessibilityIdentifier("host-button")
    }

    private var dot: some View {
        Circle()
            .fill(color)
            .frame(width: 8, height: 8)
            .accessibilityHidden(true)
    }

    private var color: Color {
        switch chip.status {
        case .online: theme.green
        case .needsPairing: .red
        case .connecting, .restoring: theme.accent
        case .unpaired, .offline: theme.muted
        }
    }
}

/// Connect Phone in its own sheet, for the host button and pages that open it in place.
struct PhoneConnectionSheet: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var phone: PhoneWorkspace

    var body: some View {
        NavigationStack {
            PhoneConnectionScreen(phone: phone, onLeave: { dismiss() })
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Done") { dismiss() }
                            .accessibilityIdentifier("phone-done")
                    }
                }
        }
    }
}

/// Connect Phone with the answer to a pairing it finished. Used in a sheet or pushed in Manage.
struct PhoneConnectionScreen: View {
    @Environment(\.magpieTheme) private var theme
    @Environment(\.workbench) private var workbench
    @ObservedObject var phone: PhoneWorkspace
    /// Closes this page, back to where it was opened.
    let onLeave: () -> Void

    var body: some View {
        ScrollView {
            PhoneConnectionPage(workspace: phone)
                .padding(16)
                .frame(maxWidth: 680)
                .frame(maxWidth: .infinity)
        }
        .background(theme.background.ignoresSafeArea())
        .navigationTitle("Connect Phone")
        .navigationBarTitleDisplayMode(.inline)
        .accessibilityHidden(phone.pairingCompletion != nil)
        .overlay {
            if let done = phone.pairingCompletion {
                PairingCompletionDialog(completion: done, onChoose: { page in
                    workbench.completePairing(page, done)
                    onLeave()
                }, onLater: {
                    phone.consumePairingCompletion(done.id)
                    onLeave()
                })
            }
        }
        .onAppear { workbench.phonePageVisible(true) }
        .onDisappear { workbench.phonePageVisible(false) }
    }
}

/// Asked once after a pairing the person started. Both destinations are equally prominent,
/// and nothing is checked in advance to suggest one.
struct PairingCompletionDialog: View {
    @Environment(\.magpieTheme) private var theme
    let completion: PairingCompletion
    let onChoose: (RootPage) -> Void
    let onLater: () -> Void

    var body: some View {
        ZStack {
            Color.black.opacity(0.35)
                .ignoresSafeArea()
                .accessibilityHidden(true)
            // Large text scrolls instead of clipping the choices.
            ViewThatFits(in: .vertical) {
                card
                ScrollView { card }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityAddTraits(.isModal)
        .accessibilityAction(.escape, onLater)
        .onAppear { UIAccessibility.post(notification: .screenChanged, argument: nil) }
    }

    private var card: some View {
        MagpieCard {
            VStack(alignment: .leading, spacing: 12) {
                Text("Connected to \(completion.hostName)")
                    .font(.headline)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                Text("Choose what this Mac opens to.")
                    .font(.subheadline)
                    .foregroundStyle(theme.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                choice("View sessions", page: .sessions, id: "pairing-view-sessions")
                choice("View usage", page: .usage, id: "pairing-view-usage")
                Button("Not now", action: onLater)
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .accessibilityIdentifier("pairing-later")
            }
            .padding(20)
        }
        .frame(maxWidth: 420)
        .padding(24)
        .frame(maxWidth: .infinity)
    }

    private func choice(_ title: LocalizedStringKey, page: RootPage, id: String) -> some View {
        Button { onChoose(page) } label: {
            Text(title).frame(maxWidth: .infinity, minHeight: 44)
        }
        .buttonStyle(.bordered)
        .controlSize(.large)
        .accessibilityIdentifier(id)
    }
}
#endif
