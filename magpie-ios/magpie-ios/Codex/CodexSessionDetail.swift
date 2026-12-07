#if os(iOS) && canImport(MagpieShared)
import SwiftUI
import UIKit
@preconcurrency import MagpieShared

/// One Codex thread on the paired Mac. It replaces the global bars with its own header and composer.
struct CodexSessionDetail: View {
    @Environment(\.magpieTheme) private var theme
    @State private var draft: String
    @State private var atLatest = true
    @State private var showsPhone = false
    let workspace: CodexSessionsWorkspace
    @ObservedObject var phone: PhoneWorkspace
    let controller: CodexController
    let state: CodexState
    let threadID: String

    init(workspace: CodexSessionsWorkspace, phone: PhoneWorkspace, controller: CodexController, state: CodexState, threadID: String) {
        self.workspace = workspace
        self.phone = phone
        self.controller = controller
        self.state = state
        self.threadID = threadID
        _draft = State(initialValue: state.draft)
    }

    private var send: CodexSendState? { state.send.flatMap { $0.threadId == threadID ? $0 : nil } }

    /// The open follow-up belongs to another thread of this Mac.
    private var otherThreadSend: CodexSendState? { state.send.flatMap { $0.threadId == threadID ? nil : $0 } }

    private var session: CodexSession? { state.sessions.sessions.first { $0.id == threadID } }

    // These changes follow the bottom. Prepending earlier pages leaves this key intact.
    private struct Latest: Equatable {
        let entry: String?
        let operation: String?
        let streamedBytes: Int
        let notices: Int
        let phase: CodexSendPhase?
        let checkFailed: Bool?
    }

    private var latest: Latest {
        Latest(entry: state.history.entries.last.map { "\($0.turn)/\($0.id)" }, operation: send?.operationId,
               streamedBytes: send?.streamed.reduce(0) { $0 + $1.text.utf8.count } ?? 0,
               notices: send?.notices.count ?? 0, phase: send?.phase, checkFailed: send?.checkFailed)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            header
            MagpieDivider()
            // Well known after the first read, so one line. The full terms open on tap.
            CollapsibleNote(
                summary: Text("Read-only session"),
                detail: Text("Read-only from this phone. Codex runs in a read-only sandbox with no network access. Approval requests are declined automatically, so it cannot change files."),
                systemImage: "lock"
            )
            .accessibilityIdentifier("codex_read_only")
            history
            MagpieDivider()
            composer
        }
        .sheet(isPresented: $showsPhone) {
            PhoneConnectionSheet(phone: phone)
        }
    }

    private var header: some View {
        let project = session.map { CodexCopy.project($0.cwd, in: CodexCopy.projects(state.sessions.sessions)) }
            ?? String(localized: "Project not provided")
        let hostName = phone.host?.displayName ?? phone.lastHostName ?? "Mac"
        return HStack(spacing: 4) {
            Button(action: controller.closeSession) {
                Label("Back", systemImage: "chevron.backward")
                    .labelStyle(.iconOnly)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .accessibilityIdentifier("codex_back")
            VStack(alignment: .leading, spacing: 2) {
                Text(CodexCopy.title(session?.title ?? ""))
                    .font(.headline)
                    .lineLimit(3)
                Text(verbatim: "\(project) · \(hostName)")
                    .font(.footnote)
                    .foregroundStyle(theme.muted)
                    .lineLimit(2)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isHeader)
            HostButton(chip: HostChip(phone), compact: true) { showsPhone = true }
        }
        .padding(.leading, 4)
        .padding(.trailing, 8)
        .frame(minHeight: 52)
    }

    private var history: some View {
        let entries = state.history.entries
        return ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 8) {
                    historyHeader
                    // Keys count from the newest entry and stay stable on older pages.
                    ForEach(entries.indices.reversed(), id: \.self) { distance in
                        entryRow(entries[entries.count - 1 - distance])
                    }
                    if let send { sendBlock(send) }
                    // Seen means the person reads the latest part, so new output may follow it.
                    Color.clear.frame(height: 1).id("codex_latest")
                        .accessibilityHidden(true)
                        .onAppear { atLatest = true }
                        .onDisappear { atLatest = false }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
            .scrollDismissesKeyboard(.interactively)
            .accessibilityIdentifier("codex_history")
            .onValueChange(of: latest) { _ in
                // Someone reading earlier history keeps their place.
                if atLatest { proxy.scrollTo("codex_latest", anchor: .bottom) }
            }
            .onAppear {
                if latest.entry != nil || latest.operation != nil { proxy.scrollTo("codex_latest", anchor: .bottom) }
            }
            .overlay(alignment: .bottomTrailing) {
                if !atLatest && (latest.entry != nil || latest.operation != nil) {
                    Button {
                        atLatest = true
                        withAnimation { proxy.scrollTo("codex_latest", anchor: .bottom) }
                    } label: {
                        Label("Jump to latest", systemImage: "arrow.down")
                            .font(.subheadline.weight(.semibold))
                            .padding(.horizontal, 14)
                            .frame(minHeight: 44)
                            .background(theme.card, in: Capsule())
                            .overlay { Capsule().strokeBorder(theme.line).allowsHitTesting(false) }
                    }
                    .buttonStyle(.plain)
                    .padding(12)
                    .accessibilityIdentifier("codex_latest")
                }
            }
        }
        .frame(maxHeight: .infinity)
    }

    @ViewBuilder
    private var historyHeader: some View {
        let history = state.history
        if history.loadingEarlier {
            ProgressView()
        } else if history.nextCursor != nil && history.phase == .ready {
            action("Load earlier messages", id: "codex_load_earlier", run: controller.loadEarlier)
                .disabled(!state.linked)
        }
        if let failure = history.earlierFailure { error(CodexCopy.error(failure)) }
        switch history.phase {
        case .loading:
            ProgressView("Loading history…")
        case .error:
            error(CodexCopy.error(history.failure))
            action("Retry", id: "codex_history_retry") { workspace.open(threadID: threadID) }
                .disabled(!state.linked)
        case .empty where send == nil:
            Text("This session has no messages yet.").foregroundStyle(theme.secondary)
        default:
            EmptyView()
        }
    }

    @ViewBuilder
    private func entryRow(_ entry: CodexEntry) -> some View {
        switch entry.kind {
        case .user, .assistant:
            bubble(entry.text, mine: entry.kind == .user, partial: entry.partial)
        case .activity:
            Text(CodexCopy.activity(entry))
                .font(.footnote.monospaced())
                .foregroundStyle(theme.secondary)
        default:
            Text(CodexCopy.turnStatus(entry))
                .font(.footnote)
                .foregroundStyle(entry.status == "failed" ? .red : theme.secondary)
        }
    }

    private func bubble(_ text: String, mine: Bool, partial: Bool = false) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            if partial { Text("Earlier part not loaded").font(.caption).foregroundStyle(theme.muted) }
            Text(verbatim: text).textSelection(.enabled)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(mine ? theme.accent.opacity(0.15) : theme.card, in: RoundedRectangle(cornerRadius: 12))
        .overlay {
            if !mine { RoundedRectangle(cornerRadius: 12).strokeBorder(theme.line).allowsHitTesting(false) }
        }
        .padding(.leading, mine ? 40 : 0)
        .frame(maxWidth: .infinity, alignment: mine ? .trailing : .leading)
    }

    private func sendBlock(_ send: CodexSendState) -> some View {
        let status = CodexCopy.sendStatus(send)
        return VStack(alignment: .leading, spacing: 8) {
            if !send.inHistory { bubble(send.text, mine: true) }
            ForEach(send.streamed, id: \.itemId) { message in
                bubble(message.text, mine: false).accessibilityIdentifier("codex_stream")
            }
            ForEach(send.notices.indices, id: \.self) { index in
                Text(CodexCopy.notice(send.notices[index])).font(.footnote).foregroundStyle(theme.secondary)
            }
            Text(status)
                .font(.footnote)
                .foregroundStyle(sendProblem(send) ? .red : theme.secondary)
                .accessibilityIdentifier("codex_send_status")
                // The only announcement for receipt changes. Streamed text is not read out.
                .onValueChange(of: status) { text in
                    guard !text.isEmpty else { return }
                    UIAccessibility.post(notification: .announcement, argument: text)
                }
            if send.checkFailed && !send.checking {
                Text("Could not reach your Mac. Check again once it is connected.")
                    .font(.footnote).foregroundStyle(.red)
            }
            if send.checking || send.phase == .sending || send.phase == .accepted || send.phase == .running {
                ProgressView()
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) { sendActions(send) }
                VStack(alignment: .leading, spacing: 4) { sendActions(send) }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("codex_send_block")
    }

    @ViewBuilder
    private func sendActions(_ send: CodexSendState) -> some View {
        if send.canResend {
            action("Send again", id: "codex_resend", run: controller.resend).disabled(!state.linked)
        }
        if send.canCheck && send.phase == .deliveryUnknown {
            action("Check delivery", id: "codex_check", run: controller.checkDelivery).disabled(!state.linked)
        }
        if send.canEditAgain { action("Edit and resend", id: "codex_edit_again", run: controller.editAgain) }
        if send.canDiscard {
            action(send.phase.terminal ? "Dismiss" : "Discard", id: "codex_discard", run: controller.discardSend)
        }
    }

    private func sendProblem(_ send: CodexSendState) -> Bool {
        guard !send.checking else { return false }
        switch send.phase {
        case .deliveryUnknown: return !(send.delivered || send.inHistory)
        case .notDelivered, .failed, .expired: return true
        default: return false
        }
    }

    /// Why sending is unavailable, most important first. The field stays editable throughout.
    private var helper: (text: String, problem: Bool)? {
        if state.draftTooLong {
            return (String(localized: "Too long: \(state.draft.utf8.count) of \(Int(state.maxPromptBytes)) bytes."), true)
        }
        if state.recordUnreadable {
            return (String(localized: "Sending is paused until the earlier follow-up is checked and removed."), true)
        }
        if let other = otherThreadSend, other.phase.unresolved {
            return (String(localized: "A follow-up in another session is still open. You can edit here, and send after going back to settle it."), false)
        }
        if send?.phase.unresolved == true {
            return (String(localized: "Settle the open follow-up before sending another."), false)
        }
        if !state.linked {
            return (String(localized: "Waiting for the connection to your Mac."), false)
        }
        if state.openThreadBusy {
            return (String(localized: "This session is running on your Mac. Keep editing and send when it finishes."), false)
        }
        return nil
    }

    private var composer: some View {
        VStack(alignment: .leading, spacing: 6) {
            if let failure = state.sendFailure { error(CodexCopy.error(failure)).accessibilityIdentifier("codex_send_failure") }
            if state.storageFailed {
                Text("Could not save the follow-up on this phone, so it was not sent. If you sent one earlier, check the session before sending again.")
                    .font(.footnote).foregroundStyle(.red)
            }
            if let helper {
                Text(helper.text)
                    .font(.footnote)
                    .foregroundStyle(helper.problem ? .red : theme.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("codex_input_helper")
            }
            if let other = otherThreadSend {
                // Always reachable, even while this thread can't send.
                Button {
                    workspace.open(threadID: other.threadId)
                } label: {
                    Label("Back to the original thread", systemImage: "arrow.uturn.backward")
                        .frame(minHeight: 44)
                }
                .accessibilityIdentifier("codex_return_original")
            }
            HStack(alignment: .bottom, spacing: 8) {
                TextField("Follow-up message", text: Binding(get: { draft }, set: { text in
                    draft = text
                    controller.updateDraft(text: text)
                }), prompt: Text("Ask a follow-up"), axis: .vertical)
                    .lineLimit(1...5)
                    .textFieldStyle(.plain)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .frame(minHeight: 44)
                    .background(theme.card, in: RoundedRectangle(cornerRadius: 8))
                    .overlay { RoundedRectangle(cornerRadius: 8).strokeBorder(theme.line).allowsHitTesting(false) }
                    .accessibilityIdentifier("codex_input")
                Button("Send", action: controller.send)
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
                    .disabled(!state.canSend)
                    .accessibilityIdentifier("codex_send")
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .background(theme.background)
        .onValueChange(of: state.draftRevision) { _ in draft = state.draft }
    }

    private func action(_ title: LocalizedStringKey, id: String, run: @escaping () -> Void) -> some View {
        Button(title, action: run)
            .buttonStyle(.bordered)
            .controlSize(.large)
            .accessibilityIdentifier(id)
    }

    private func error(_ message: String) -> some View {
        Text(message).font(.footnote).foregroundStyle(.red)
    }
}
#endif
