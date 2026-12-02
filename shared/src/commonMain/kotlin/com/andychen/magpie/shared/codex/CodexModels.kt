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
 * delivery. ACCEPTED onwards come from the Mac's record of the operation.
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
    val phase: CodexSendPhase
)

data class CodexStreamMessage(val itemId: String, val text: String)

data class CodexNotice(val kind: String, val text: String)

data class CodexSendState(
    val operationId: String,
    val threadId: String,
    val text: String,
    val phase: CodexSendPhase,
    /** Host error code for FAILED and INTERRUPTED. */
    val error: String? = null,
    val streamed: List<CodexStreamMessage> = emptyList(),
    val notices: List<CodexNotice> = emptyList(),
    /** A delivery check is in flight. */
    val checking: Boolean = false,
    /** The last delivery check got no usable answer. */
    val checkFailed: Boolean = false,
    /** The session history already shows this follow-up. */
    val inHistory: Boolean = false
) {
    val canResend: Boolean get() = phase == CodexSendPhase.NOT_DELIVERED
    val canCheck: Boolean
        get() = !checking && (phase == CodexSendPhase.DELIVERY_UNKNOWN || phase == CodexSendPhase.ACCEPTED ||
            phase == CodexSendPhase.RUNNING)
    val canDiscard: Boolean
        get() = phase == CodexSendPhase.NOT_DELIVERED || phase == CodexSendPhase.EXPIRED || phase.terminal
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
    val storageFailed: Boolean = false
) {
    val draftTooLong: Boolean get() = draft.encodeToByteArray().size > maxPromptBytes

    val canSend: Boolean
        get() = linked && availability == CodexAvailability.READY && history.threadId != null &&
            draft.isNotBlank() && !draftTooLong && '\u0000' !in draft && send?.phase?.unresolved != true
}

const val DEFAULT_MAX_PROMPT_BYTES = 4000
const val CODEX_PENDING_EXPIRY_MS = 7L * 24 * 60 * 60 * 1000
