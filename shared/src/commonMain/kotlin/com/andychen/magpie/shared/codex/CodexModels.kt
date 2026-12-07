package com.andychen.magpie.shared.codex

/** Whether the paired Mac lets this phone use Codex. */
enum class CodexAvailability { UNKNOWN, CHECKING, READY, DISABLED, UNSUPPORTED, UNAUTHORIZED, OFFLINE, ERROR }

enum class CodexPhase { IDLE, LOADING, READY, EMPTY, ERROR }

data class CodexSession(
    val id: String,
    val title: String,
    val cwd: String,
    /** Unix seconds. */
    val updatedAt: Long,
    val busy: Boolean
)

enum class CodexEntryKind { USER, ASSISTANT, ACTIVITY, STATUS }

data class CodexEntry(
    val id: String,
    val turn: String,
    val kind: CodexEntryKind,
    val text: String,
    /** Set on a user message that a phone sent under this operation id. */
    val operationId: String? = null,
    val activity: String? = null,
    val status: String? = null,
    /** The start of this message is on an earlier page. */
    val partial: Boolean = false
)

/**
 * Where one follow-up stands. SENDING to NOT_DELIVERED are this phone's view of
 * delivery. ACCEPTED onwards come from the Mac's record of the operation. A
 * delivered follow-up whose record the Mac lost stays DELIVERY_UNKNOWN.
 */
enum class CodexSendPhase {
    SENDING, DELIVERY_UNKNOWN, NOT_DELIVERED, ACCEPTED, RUNNING, COMPLETED, FAILED, INTERRUPTED, EXPIRED;

    val terminal: Boolean get() = this == COMPLETED || this == FAILED || this == INTERRUPTED

    /** Not finished on the Mac, so no other follow-up may start until this one is settled or discarded. */
    val unresolved: Boolean get() = !terminal
}

/** The record a platform stores before a follow-up is written to the connection. */
data class CodexPendingSend(
    val operationId: String,
    val threadId: String,
    val text: String,
    val createdAtMs: Long,
    val phase: CodexSendPhase,
    /**
     * The Mac acknowledged this follow-up, sent its events or the session
     * history shows it. It is never sent again under this id.
     */
    val delivered: Boolean = false
) {
    constructor(operationId: String, threadId: String, text: String, createdAtMs: Long, phase: CodexSendPhase) :
        this(operationId, threadId, text, createdAtMs, phase, false)
}

data class CodexStreamMessage(val itemId: String, val text: String)

data class CodexNotice(val kind: String, val text: String)

data class CodexSendState(
    val operationId: String,
    val threadId: String,
    val text: String,
    val phase: CodexSendPhase,
    /**
     * Host error code for FAILED and INTERRUPTED. On DELIVERY_UNKNOWN,
     * `unknown_operation` means the Mac no longer has a record of it.
     */
    val error: String? = null,
    val streamed: List<CodexStreamMessage> = emptyList(),
    val notices: List<CodexNotice> = emptyList(),
    /** A delivery check is in flight. */
    val checking: Boolean = false,
    /** The last delivery check got no usable answer. */
    val checkFailed: Boolean = false,
    /** The session history already shows this follow-up. */
    val inHistory: Boolean = false,
    /** Stored with the record. See [CodexPendingSend.delivered]. */
    val delivered: Boolean = false
) {
    /**
     * It reached the Mac, but the Mac no longer has a record of it, so its
     * outcome is unknown. It stays DELIVERY_UNKNOWN and is never sent again.
     * The session history shows what ran, and the person may discard it.
     */
    val forgottenByMac: Boolean
        get() = phase == CodexSendPhase.DELIVERY_UNKNOWN && delivered && error == UNKNOWN_OPERATION

    /**
     * Only a follow-up the Mac never saw goes out again. Any proof of delivery overrules that.
     * NOT_DELIVERED is only reached in this run, after the Mac answered `unknown_operation` and
     * the whole session was read without it. A stored one comes back as DELIVERY_UNKNOWN.
     */
    val canResend: Boolean get() = phase == CodexSendPhase.NOT_DELIVERED && !delivered && !inHistory
    val canCheck: Boolean
        get() = !checking && (phase == CodexSendPhase.DELIVERY_UNKNOWN || phase == CodexSendPhase.ACCEPTED ||
            phase == CodexSendPhase.RUNNING)

    /**
     * Includes DELIVERY_UNKNOWN once the Mac answered that it has no record of it, whether or
     * not the session could be read. Discarding sends nothing.
     */
    val canDiscard: Boolean
        get() = phase == CodexSendPhase.NOT_DELIVERED || phase == CodexSendPhase.EXPIRED || phase.terminal ||
            phase == CodexSendPhase.DELIVERY_UNKNOWN && error == UNKNOWN_OPERATION
    /** The Mac recorded that this did not finish, so its text may go out again under a new id. */
    val canEditAgain: Boolean get() = phase == CodexSendPhase.FAILED || phase == CodexSendPhase.INTERRUPTED
}

data class CodexSessionsState(
    val phase: CodexPhase = CodexPhase.IDLE,
    val sessions: List<CodexSession> = emptyList(),
    val nextCursor: String? = null,
    val loadingMore: Boolean = false,
    val failure: String? = null,
    val moreFailure: String? = null
)

data class CodexHistoryState(
    val threadId: String? = null,
    val phase: CodexPhase = CodexPhase.IDLE,
    val entries: List<CodexEntry> = emptyList(),
    val nextCursor: String? = null,
    val loadingEarlier: Boolean = false,
    val failure: String? = null,
    val earlierFailure: String? = null
)

data class CodexState(
    /** An authorized connection to the Mac is open. */
    val linked: Boolean = false,
    val availability: CodexAvailability = CodexAvailability.UNKNOWN,
    val maxPromptBytes: Int = DEFAULT_MAX_PROMPT_BYTES,
    val sessions: CodexSessionsState = CodexSessionsState(),
    val history: CodexHistoryState = CodexHistoryState(),
    val draft: String = "",
    /** Changes when the controller, not the person typing, replaces the draft. */
    val draftRevision: Int = 0,
    val send: CodexSendState? = null,
    /** Why the last follow-up was refused before the Mac ran anything. */
    val sendFailure: String? = null,
    val storageFailed: Boolean = false,
    /**
     * The stored follow-up record could not be read or its owner could not be
     * confirmed. It may hide a follow-up that already ran, so nothing new is
     * sent until the person checks the Mac and removes the record.
     */
    val recordUnreadable: Boolean = false,
    /**
     * The unreadable record is being removed and the store read again.
     * [recordUnreadable] stays set until that read succeeds.
     */
    val recordDiscarding: Boolean = false
) {
    val draftTooLong: Boolean get() = draft.encodeToByteArray().size > maxPromptBytes

    /** The Mac last listed the open session as running a turn. A refresh of the list clears it. */
    val openThreadBusy: Boolean
        get() = history.threadId != null && sessions.sessions.any { it.id == history.threadId && it.busy }

    /** The Mac last listed the session of the open follow-up, which may not be the open session, as running a turn. */
    val resendThreadBusy: Boolean
        get() = send != null && sessions.sessions.any { it.id == send.threadId && it.busy }

    /** [CodexSendState.canResend], and the connection, the store and that follow-up's session allow it now. */
    val canResendNow: Boolean
        get() = send?.canResend == true && linked && availability == CodexAvailability.READY && !recordUnreadable &&
            !resendThreadBusy

    val canSend: Boolean
        get() = linked && availability == CodexAvailability.READY && history.threadId != null &&
            draft.isNotBlank() && !draftTooLong && '\u0000' !in draft && send?.phase?.unresolved != true &&
            !recordUnreadable && !openThreadBusy
}

internal const val UNKNOWN_OPERATION = "unknown_operation"

const val DEFAULT_MAX_PROMPT_BYTES = 4000
const val CODEX_PENDING_EXPIRY_MS = 7L * 24 * 60 * 60 * 1000
