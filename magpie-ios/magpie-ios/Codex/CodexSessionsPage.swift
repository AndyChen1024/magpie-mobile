#if os(iOS) && canImport(MagpieShared)
import SwiftUI
@preconcurrency import MagpieShared

struct CodexSessionsPage: View {
    @Environment(\.magpieTheme) private var theme
    @ObservedObject var workspace: CodexSessionsWorkspace
    let onOpenPhone: () -> Void

    var body: some View {
        Group {
            switch workspace.phoneStatus {
            case .unpaired, .authorizationExpired:
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        phoneHint(workspace.phoneStatus == .authorizationExpired
                                  ? "This phone is no longer authorized on your Mac. Pair again in Connect Phone. The list below is demo data."
                                  : "Pair a Mac in More → Connect Phone to see its Codex sessions here. The list below is demo data.")
                            .accessibilityIdentifier("codex_pair_hint")
                        SessionsPage()
                    }
                    .padding(16)
                }
            default:
                Group {
                    if let state = workspace.state, let controller = workspace.controller, let threadID = state.history.threadId {
                        CodexSessionDetail(controller: controller, state: state, threadID: threadID)
                            .id(threadID)
                    } else {
                        sessionList(workspace.state, controller: workspace.controller)
                    }
                }
                .id(workspace.generation)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .foregroundStyle(theme.ink)
        .tint(theme.accent)
    }

    private func sessionList(_ state: CodexState?, controller: CodexController?) -> some View {
        let linked = state?.linked == true
        return ScrollView {
            LazyVStack(alignment: .leading, spacing: 12) {
                HStack {
                    Text("Codex on your Mac").font(.headline).accessibilityAddTraits(.isHeader)
                    Spacer()
                    Button("Refresh") { controller?.refresh() }
                        .buttonStyle(.bordered)
                        .controlSize(.large)
                        .disabled(!linked)
                }
                if !linked {
                    phoneHint("Not connected to your Mac. It reconnects from Connect Phone.")
                        .accessibilityIdentifier("codex_offline")
                }
                if let state {
                    if let send = state.send {
                        MagpieCard {
                            Button {
                                controller?.openSession(threadId: send.threadId)
                            } label: {
                                Label("One follow-up is still open. Tap to review it.", systemImage: "bubble.left")
                                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                                    .padding(.horizontal, 12)
                            }
                            .buttonStyle(.plain)
                            .foregroundStyle(theme.accent)
                            .accessibilityIdentifier("codex_pending")
                        }
                    }
                    availability(state)
                    if state.availability == .ready || !state.sessions.sessions.isEmpty {
                        sessionRows(state.sessions, linked: linked, controller: controller)
                    }
                }
            }
            .padding(16)
        }
        .accessibilityIdentifier("codex_sessions")
    }

    @ViewBuilder
    private func availability(_ state: CodexState) -> some View {
        switch state.availability {
        case .disabled:
            sessionMessage("Codex access is turned off on your Mac. Turn it on for Connect Phone on the Mac, then refresh.")
        case .unsupported:
            sessionMessage("The Connect Phone plugin on this Mac does not offer Codex sessions. Update the plugin on the Mac.")
        case .unauthorized:
            phoneHint("This phone is no longer authorized on your Mac. Pair again in Connect Phone.")
        case .error:
            sessionMessage("Could not load Codex sessions from your Mac.")
        case .offline where state.linked:
            sessionMessage("No reply from your Mac. Check the connection and try again.")
        case .unknown, .checking:
            if state.linked && state.sessions.sessions.isEmpty {
                sessionMessage("Checking Codex on your Mac…")
                ProgressView()
            }
        default:
            EmptyView()
        }
    }

    @ViewBuilder
    private func sessionRows(_ sessions: CodexSessionsState, linked: Bool, controller: CodexController?) -> some View {
        if !sessions.sessions.isEmpty {
            MagpieCard {
                ForEach(sessions.sessions, id: \.id) { session in
                    if session.id != sessions.sessions.first?.id { MagpieDivider() }
                    Button {
                        controller?.openSession(threadId: session.id)
                    } label: {
                        sessionRow(session)
                    }
                    .buttonStyle(.plain)
                }
            }
        } else if sessions.phase == .empty {
            sessionMessage("No Codex sessions on this Mac yet.")
        } else if sessions.phase == .loading {
            sessionMessage("Loading sessions…")
            ProgressView()
        }
        if let failure = sessions.failure ?? sessions.moreFailure {
            Text(CodexCopy.error(failure)).font(.footnote).foregroundStyle(.red)
        }
        if sessions.loadingMore {
            ProgressView()
        } else if sessions.nextCursor != nil {
            Button(action: { controller?.loadMoreSessions() }) {
                Text("Load more").frame(maxWidth: .infinity)
            }
            .buttonStyle(.bordered)
            .controlSize(.large)
            .disabled(!linked)
            .accessibilityIdentifier("codex_sessions_more")
        }
    }

    private func sessionRow(_ session: CodexSession) -> some View {
        let updated = Date(timeIntervalSince1970: Double(session.updatedAt))
        return HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 4) {
                Text(CodexCopy.title(session.title)).font(.headline).lineLimit(2)
                HStack(spacing: 4) {
                    if !session.cwd.isEmpty { Text(verbatim: session.cwd + " ·") }
                    Text(updated, style: .relative)
                }
                .font(.footnote)
                .foregroundStyle(theme.muted)
                .lineLimit(1)
            }
            Spacer(minLength: 0)
            if session.busy { Text("Running").font(.footnote).foregroundStyle(theme.secondary) }
            Image(systemName: "chevron.right").font(.footnote).foregroundStyle(theme.muted).accessibilityHidden(true)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .frame(minHeight: 56)
        .contentShape(Rectangle())
    }

    private func sessionMessage(_ message: LocalizedStringKey) -> some View {
        MagpieCard {
            Text(message).foregroundStyle(theme.secondary).padding(14)
        }
        .accessibilityIdentifier("codex_availability")
    }

    private func phoneHint(_ message: LocalizedStringKey) -> some View {
        MagpieCard {
            VStack(alignment: .leading, spacing: 8) {
                Text(message).foregroundStyle(theme.secondary)
                Button("Open Connect Phone", action: onOpenPhone)
                    .buttonStyle(.bordered)
                    .controlSize(.large)
            }
            .padding(14)
        }
    }
}
#endif
