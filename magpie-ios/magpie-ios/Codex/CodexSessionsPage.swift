#if os(iOS) && canImport(MagpieShared)
import SwiftUI
@preconcurrency import MagpieShared

/// The Sessions root: continue the last thread, or pick a recent one from the paired Mac.
struct CodexSessionsPage: View {
    @Environment(\.magpieTheme) private var theme
    @ObservedObject var workspace: CodexSessionsWorkspace
    @ObservedObject var phone: PhoneWorkspace
    let onOpenPhone: () -> Void
    let onOpenDemo: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            #if DEBUG
            if CodexFixture.isEnabled { CodexFixtureNote(relay: CodexFixture.relay) }
            #endif
            page
        }
    }

    private var page: some View {
        Group {
            if let state = workspace.state, let controller = workspace.controller, let threadID = state.history.threadId {
                CodexSessionDetail(workspace: workspace, phone: phone, controller: controller, state: state, threadID: threadID)
                    .id(threadID)
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 12) {
                        header
                        content
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                }
                .accessibilityIdentifier("codex_sessions")
            }
        }
        // A different Mac or device identity starts with a fresh list position.
        .id(workspace.generation)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .foregroundStyle(theme.ink)
        .tint(theme.accent)
    }

    private var header: some View {
        HStack(alignment: .firstTextBaseline) {
            Text("Sessions")
                .font(.largeTitle.weight(.bold))
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 8)
            if let state = workspace.state, let controller = workspace.controller {
                Button(action: controller.refresh) {
                    Label("Refresh", systemImage: "arrow.clockwise").labelStyle(.iconOnly)
                }
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
                .foregroundStyle(theme.muted)
                .disabled(!state.linked)
                .accessibilityIdentifier("codex_refresh")
            }
        }
    }

    @ViewBuilder
    private var content: some View {
        switch workspace.phoneStatus {
        case .restoring:
            // The saved pairing is still being read. Neither "not paired" nor samples flash first.
            ProgressView("Restoring connection…")
                .frame(maxWidth: .infinity)
                .padding(.vertical, 32)
                .accessibilityIdentifier("codex_restoring")
        case .unpaired:
            connectCard
        case .authorizationExpired:
            revokedCard
        default:
            if let state = workspace.state, let controller = workspace.controller {
                sessionList(state, controller: controller)
            } else {
                // The Mac is still being reached. Nothing is shown in its place, not even samples.
                ProgressView("Connecting to Mac…")
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 32)
                    .accessibilityIdentifier("codex_connecting")
            }
        }
    }

    private var connectCard: some View {
        MagpieCard {
            VStack(alignment: .leading, spacing: 10) {
                Label("Connect a Mac", systemImage: "desktopcomputer")
                    .font(.headline)
                Text("Pair this phone with a Mac to continue its Codex sessions here.")
                    .font(.subheadline)
                    .foregroundStyle(theme.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                Button(action: onOpenPhone) {
                    Label("Scan Pairing Code", systemImage: "qrcode.viewfinder")
                        .foregroundStyle(theme.background)
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("codex_pair")
                Button("View demo sessions", action: onOpenDemo)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("codex_demo")
            }
            .padding(16)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("codex_pair_hint")
    }

    private var revokedCard: some View {
        MagpieCard {
            VStack(alignment: .leading, spacing: 10) {
                Label("Pair again", systemImage: "lock")
                    .font(.headline)
                Text("This Mac no longer authorizes this device. Scan a new pairing code to continue.")
                    .font(.subheadline)
                    .foregroundStyle(theme.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                Button(action: onOpenPhone) {
                    Label("Scan Again", systemImage: "qrcode.viewfinder")
                        .foregroundStyle(theme.background)
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("codex_scan_again")
            }
            .padding(16)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("codex_revoked")
    }

    @ViewBuilder
    private func sessionList(_ state: CodexState, controller: CodexController) -> some View {
        let listed = state.availability == .ready || !state.sessions.sessions.isEmpty
        if !state.linked {
            notice("Disconnected from your Mac. The list is from the last read. Reconnect from Connect Phone.")
                .accessibilityIdentifier("codex_offline")
        }
        if state.recordUnreadable {
            unreadableRecord(state, controller: controller)
        }
        if let send = state.send {
            MagpieCard {
                Button {
                    workspace.open(threadID: send.threadId)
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
        if listed {
            let projects = CodexCopy.projects(state.sessions.sessions)
            if let last = workspace.lastThreadID {
                continueCard(last, in: state.sessions.sessions, projects: projects)
            }
            recentSessions(state.sessions, projects: projects, linked: state.linked, controller: controller)
        }
    }

    private func unreadableRecord(_ state: CodexState, controller: CodexController) -> some View {
        MagpieCard {
            VStack(alignment: .leading, spacing: 8) {
                Label("Check an earlier follow-up on the original Mac", systemImage: "exclamationmark.triangle")
                    .font(.headline)
                Text("A follow-up saved on this phone can’t be read or matched to a Mac and device. It may already have run. Check the session on the original Mac, then remove the record to send new follow-ups.")
                    .font(.subheadline)
                    .foregroundStyle(theme.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                Button("Checked, remove record", action: controller.discardUnreadableRecord)
                    .buttonStyle(.bordered)
                    .controlSize(.large)
                    .disabled(state.recordDiscarding)
                    .accessibilityIdentifier("codex_unreadable_remove")
            }
            .padding(14)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("codex_unreadable")
    }

    /// Metadata comes only from the current list. A thread outside it opens by its ID.
    private func continueCard(_ threadID: String, in sessions: [CodexSession], projects: [String: String]) -> some View {
        let session = sessions.first { $0.id == threadID }
        return Button {
            workspace.open(threadID: threadID)
        } label: {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 6) {
                    Label("Continue where you left off", systemImage: "clock")
                        .font(.caption.weight(.semibold))
                    if let session {
                        Text(CodexCopy.title(session.title))
                            .font(.title3.weight(.semibold))
                            .multilineTextAlignment(.leading)
                        Text(verbatim: "\(CodexCopy.project(session.cwd, in: projects)) · \(CodexCopy.time(session.updatedAt))")
                            .font(.footnote)
                    } else {
                        Text("Continue last session")
                            .font(.title3.weight(.semibold))
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: "arrow.right.circle.fill")
                    .font(.title2)
                    .accessibilityHidden(true)
            }
            .foregroundStyle(theme.background)
            .padding(16)
            .frame(minHeight: 56)
            .background(theme.accent, in: RoundedRectangle(cornerRadius: 14))
            .contentShape(RoundedRectangle(cornerRadius: 14))
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("codex_continue")
    }

    @ViewBuilder
    private func availability(_ state: CodexState) -> some View {
        switch state.availability {
        case .disabled:
            notice("Codex access is turned off on your Mac. Turn it on for Connect Phone on the Mac, then refresh.")
        case .unsupported:
            notice("The Connect Phone plugin on this Mac does not offer Codex sessions. Update the plugin on the Mac.")
        case .unauthorized:
            notice("This phone is no longer authorized on your Mac. Pair again in Connect Phone.")
        case .error:
            notice("Could not load Codex sessions from your Mac.")
        case .offline where state.linked:
            notice("No reply from your Mac. Check the connection and try again.")
        case .unknown, .checking:
            if state.linked && state.sessions.sessions.isEmpty {
                notice("Checking Codex on your Mac…")
                ProgressView()
            }
        default:
            EmptyView()
        }
    }

    @ViewBuilder
    private func recentSessions(
        _ sessions: CodexSessionsState, projects: [String: String], linked: Bool, controller: CodexController
    ) -> some View {
        if !sessions.sessions.isEmpty {
            Text("Recent sessions")
                .font(.headline)
                .padding(.top, 4)
                .accessibilityAddTraits(.isHeader)
            // Groups follow the Mac's order. A row is never moved to fit a group.
            ForEach(Self.dayRuns(sessions.sessions), id: \.first?.id) { run in
                if let first = run.first {
                    Text(Self.day(first.updatedAt))
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(theme.muted)
                        .accessibilityAddTraits(.isHeader)
                }
                MagpieCard {
                    ForEach(run, id: \.id) { session in
                        if session.id != run.first?.id { MagpieDivider() }
                        Button {
                            workspace.open(threadID: session.id)
                        } label: {
                            sessionRow(session, project: CodexCopy.project(session.cwd, in: projects))
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("codex_session_\(session.id)")
                    }
                }
            }
        } else if sessions.phase == .empty {
            notice("No Codex sessions on this Mac yet.")
        } else if sessions.phase == .loading {
            notice("Loading sessions…")
            ProgressView()
        }
        if let failure = sessions.failure ?? sessions.moreFailure {
            Text(CodexCopy.error(failure)).font(.footnote).foregroundStyle(.red)
        }
        if sessions.loadingMore {
            ProgressView()
        } else if sessions.nextCursor != nil {
            Button(action: { controller.loadMoreSessions() }) {
                Text("Load more").frame(maxWidth: .infinity)
            }
            .buttonStyle(.bordered)
            .controlSize(.large)
            .disabled(!linked)
            .accessibilityIdentifier("codex_sessions_more")
        }
    }

    private func sessionRow(_ session: CodexSession, project: String) -> some View {
        let time = CodexCopy.time(session.updatedAt)
        return HStack(alignment: .top, spacing: 12) {
            Image(systemName: "bubble.left")
                .font(.body)
                .foregroundStyle(theme.secondary)
                .frame(width: 24)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) {
                Text(CodexCopy.title(session.title))
                    .font(.headline)
                    .lineLimit(3)
                    .multilineTextAlignment(.leading)
                HStack(spacing: 4) {
                    Text(verbatim: project)
                    if session.busy {
                        Text(verbatim: "·")
                        Text("Running").foregroundStyle(theme.accent)
                    }
                }
                .font(.footnote)
                .foregroundStyle(theme.muted)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Text(verbatim: time)
                .font(.footnote.monospacedDigit())
                .foregroundStyle(theme.muted)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .frame(minHeight: 56)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }

    private func notice(_ message: LocalizedStringKey) -> some View {
        MagpieCard {
            Text(message)
                .foregroundStyle(theme.secondary)
                .fixedSize(horizontal: false, vertical: true)
                .padding(14)
        }
        .accessibilityIdentifier("codex_availability")
    }

    /// Consecutive sessions in the same group: today, yesterday or earlier, in local time.
    static func dayRuns(_ sessions: [CodexSession], now: Date = .now, calendar: Calendar = .current) -> [[CodexSession]] {
        sessions.reduce(into: [[CodexSession]]()) { runs, session in
            if let previous = runs.last?.last,
               day(previous.updatedAt, now: now, calendar: calendar) == day(session.updatedAt, now: now, calendar: calendar) {
                runs[runs.count - 1].append(session)
            } else {
                runs.append([session])
            }
        }
    }

    static func day(_ updatedAt: Int64, now: Date = .now, calendar: Calendar = .current) -> String {
        let value = date(updatedAt)
        if calendar.isDate(value, inSameDayAs: now) { return String(localized: "Today") }
        if let yesterday = calendar.date(byAdding: .day, value: -1, to: now), calendar.isDate(value, inSameDayAs: yesterday) {
            return String(localized: "Yesterday")
        }
        return String(localized: "Earlier")
    }

    private static func date(_ updatedAt: Int64) -> Date {
        Date(timeIntervalSince1970: Double(updatedAt))
    }
}

#if DEBUG
/// The scripted Mac's banner. One line, with how many follow-ups were written to it.
private struct CodexFixtureNote: View {
    @ObservedObject var relay: CodexFixtureRelay

    var body: some View {
        CollapsibleNote(
            summary: Text("Fixture data · no Mac · \(relay.sends) sent"),
            detail: Text("Scripted sessions in memory. Add [lost] to a follow-up to lose its reply and its first check."),
            systemImage: "testtube.2"
        )
        .accessibilityIdentifier("codex_fixture")
    }
}
#endif
#endif
