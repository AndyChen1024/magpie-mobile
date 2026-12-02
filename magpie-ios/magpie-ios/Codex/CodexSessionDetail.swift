#if os(iOS) && canImport(MagpieShared)
import SwiftUI
@preconcurrency import MagpieShared

struct CodexSessionDetail: View {
    @Environment(\.magpieTheme) private var theme
    @State private var draft: String
    let controller: CodexController
    let state: CodexState
    let threadID: String

    init(controller: CodexController, state: CodexState, threadID: String) {
        self.controller = controller
        self.state = state
        self.threadID = threadID
        _draft = State(initialValue: state.draft)
    }

    private var send: CodexSendState? { state.send.flatMap { $0.threadId == threadID ? $0 : nil } }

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
            HStack(spacing: 4) {
                Button(action: controller.closeSession) {
                    Label("Back", systemImage: "chevron.backward")
                        .labelStyle(.iconOnly)
                        .frame(width: 44, height: 44)
                }
                .accessibilityIdentifier("codex_back")
                Text(CodexCopy.title(state.sessions.sessions.first { $0.id == threadID }?.title ?? ""))
                    .font(.headline)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
            }
            Text("Read-only from this phone. Codex runs in a read-only sandbox with no network access. Approval requests are declined automatically, so it cannot change files.")
                .font(.footnote)
                .foregroundStyle(theme.secondary)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(theme.control)
                .accessibilityIdentifier("codex_read_only")
            history
            MagpieDivider()
            composer
        }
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
                    Color.clear.frame(height: 1).id("codex_latest").accessibilityHidden(true)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
            .scrollDismissesKeyboard(.interactively)
            .accessibilityIdentifier("codex_history")
            .onValueChange(of: latest) { _ in
                proxy.scrollTo("codex_latest", anchor: .bottom)
            }
            .onAppear {
                if latest.entry != nil || latest.operation != nil { proxy.scrollTo("codex_latest", anchor: .bottom) }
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
            action("Retry", id: "codex_history_retry") { controller.openSession(threadId: threadID) }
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
        VStack(alignment: .leading, spacing: 8) {
            if !send.inHistory { bubble(send.text, mine: true) }
            ForEach(send.streamed, id: \.itemId) { message in
                bubble(message.text, mine: false).accessibilityIdentifier("codex_stream")
            }
            ForEach(send.notices.indices, id: \.self) { index in
                Text(CodexCopy.notice(send.notices[index])).font(.footnote).foregroundStyle(theme.secondary)
            }
            Text(CodexCopy.sendStatus(send))
                .font(.footnote)
                .foregroundStyle(sendProblem(send) ? .red : theme.secondary)
                .accessibilityIdentifier("codex_send_status")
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
        .accessibilityIdentifier("codex_send_block")
    }

    @ViewBuilder
    private func sendActions(_ send: CodexSendState) -> some View {
        if send.canResend {
            action("Send again", id: "codex_resend", run: controller.resend).disabled(!state.linked)
        }
        if send.canCheck && send.phase == .deliveryUnknown {
            action("Check again", id: "codex_check", run: controller.checkDelivery).disabled(!state.linked)
        }
        if send.canEditAgain { action("Edit and resend", id: "codex_edit_again", run: controller.editAgain) }
        if send.canDiscard {
            action(send.phase.terminal ? "Dismiss" : "Discard", id: "codex_discard", run: controller.discardSend)
        }
    }

    private func sendProblem(_ send: CodexSendState) -> Bool {
        guard !send.checking else { return false }
        switch send.phase {
        case .deliveryUnknown, .notDelivered, .failed, .expired: return true
        default: return false
        }
    }

    private var composer: some View {
        VStack(alignment: .leading, spacing: 4) {
            if let failure = state.sendFailure { error(CodexCopy.error(failure)).accessibilityIdentifier("codex_send_failure") }
            if state.storageFailed {
                Text("Could not save the follow-up on this phone, so it was not sent. If you sent one earlier, check the session before sending again.")
                    .font(.footnote).foregroundStyle(.red)
            }
            if state.draftTooLong {
                Text("Too long: \(state.draft.utf8.count) of \(Int(state.maxPromptBytes)) bytes.")
                    .font(.footnote).foregroundStyle(.red)
                    .accessibilityIdentifier("codex_input_helper")
            } else if state.send?.phase.unresolved == true {
                Text("Settle the open follow-up before sending another.").font(.footnote).foregroundStyle(theme.secondary)
            } else if !state.linked {
                Text("Waiting for the connection to your Mac.").font(.footnote).foregroundStyle(theme.secondary)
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
