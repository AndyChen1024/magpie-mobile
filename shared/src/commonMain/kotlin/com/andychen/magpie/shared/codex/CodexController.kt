package com.andychen.magpie.shared.codex

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

class CodexObservation internal constructor(private val job: Job) {
    fun cancel() = job.cancel()
}

/**
 * Sessions, history and one follow-up at a time on the paired Mac's Codex.
 *
 * A follow-up is written to the connection once per explicit tap. When its
 * reply is lost the controller only asks the Mac what it recorded.
 */
class CodexController internal constructor(
    private val link: CodexLink,
    private val store: CodexPendingStore,
    private val clock: CodexClock,
    private val ids: CodexOperationIds,
    dispatcher: CoroutineDispatcher
) {
    constructor(link: CodexLink, store: CodexPendingStore, clock: CodexClock, ids: CodexOperationIds) :
        this(link, store, clock, ids, Dispatchers.Main.immediate)

    private sealed interface Inbound {
        class Link(val available: Boolean) : Inbound
        class Event(val body: String) : Inbound
    }

    private class Write(val pending: CodexPendingSend?, val done: CompletableDeferred<Boolean>?)

    /** Where this phone is in the Mac's event sequence for the tracked operation. */
    private class Position(var epoch: JsonPrimitive? = null, var lastSeq: Long = 0, var resyncing: Boolean = false)

    /** MISSING stopped at a page limit. ABSENT read the session to its start without finding it. */
    private enum class Scan { FOUND, MISSING, ABSENT, FAILED }

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val states = MutableStateFlow(CodexState())
    val state: CodexState get() = states.value

    private val inbound = Channel<Inbound>(Channel.UNLIMITED)
    private val writes = Channel<Write>(Channel.UNLIMITED)
    private var attachment: CodexLinkAttachment? = null
    private val drafts = HashMap<String, String>()
    private var pieces: List<CodexPiece> = emptyList()
    private var pending: CodexPendingSend? = null
    private var position = Position()
    private var sendInFlight = false
    private var listRevision = 0L
    private var historyRevision = 0L
    private var reconciliation: Job? = null
    /** The last record change the store refused. It is written again when the connection returns or a check starts. */
    private var unsaved = false

    fun observe(observer: CodexObserver): CodexObservation = CodexObservation(scope.launch {
        states.collect { observer.onState(it) }
    })

    /** Restores an unresolved follow-up, then follows the connection. */
    fun start() {
        if (attachment != null) return
        scope.launch {
            for (write in writes) write.done.let { done ->
                val saved = try {
                    if (write.pending == null) store.clear() else store.save(write.pending)
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                // Every write holds the whole record, so a later success also stores what an earlier failure lost.
                val recovered = saved && unsaved
                if (saved) unsaved = false else if (done == null) unsaved = true
                when {
                    done != null -> done.complete(saved)
                    !saved -> states.value = state.copy(storageFailed = true)
                    recovered -> states.value = state.copy(storageFailed = false)
                }
            }
        }
        scope.launch {
            restore()
            for (message in inbound) {
                when (message) {
                    is Inbound.Link -> onLink(message.available)
                    is Inbound.Event -> onEvent(message.body)
                }
            }
        }
        attachment = link.attach(object : CodexLinkListener {
            override fun onAvailable(available: Boolean) {
                inbound.trySend(Inbound.Link(available))
            }

            override fun onEvent(event: String) {
                inbound.trySend(Inbound.Event(event))
            }
        })
    }

    fun refresh() {
        scope.launch { loadStatus() }
    }

    fun loadMoreSessions() {
        scope.launch {
            val sessions = state.sessions
            val cursor = sessions.nextCursor ?: return@launch
            if (sessions.loadingMore) return@launch
            val revision = listRevision
            states.value = state.copy(sessions = sessions.copy(loadingMore = true, moreFailure = null))
            val reply = parseCodexObject(link.request("codex.sessions.list", codexCursorFields(cursor)))
            if (revision != listRevision) return@launch
            val page = reply?.takeIf { it.failure() == null }?.let(::parseCodexSessions)
            val current = state.sessions
            states.value = state.copy(sessions = if (page == null) {
                current.copy(loadingMore = false, moreFailure = reply?.failure() ?: NO_REPLY)
            } else {
                val known = current.sessions.mapTo(HashSet()) { it.id }
                current.copy(
                    sessions = current.sessions + page.sessions.filter { it.id !in known },
                    nextCursor = page.nextCursor, loadingMore = false
                )
            })
        }
    }

    fun openSession(threadId: String) {
        scope.launch {
            val history = state.history
            if (history.threadId == threadId && history.phase != CodexPhase.ERROR) return@launch
            keepDraft()
            pieces = emptyList()
            val revision = ++historyRevision
            states.value = state.copy(
                history = CodexHistoryState(threadId, CodexPhase.LOADING),
                draft = drafts[threadId].orEmpty(), draftRevision = state.draftRevision + 1, sendFailure = null
            )
            readHistory(threadId, revision, cursor = null, loaded = emptyList(), scanFor = null, publish = true)
        }
    }

    fun closeSession() {
        scope.launch {
            keepDraft()
            pieces = emptyList()
            historyRevision++
            states.value = state.copy(
                history = CodexHistoryState(), draft = "", draftRevision = state.draftRevision + 1, sendFailure = null
            )
        }
    }

    fun loadEarlier() {
        scope.launch {
            val history = state.history
            val threadId = history.threadId ?: return@launch
            val cursor = history.nextCursor ?: return@launch
            if (history.loadingEarlier || history.phase == CodexPhase.LOADING) return@launch
            states.value = state.copy(history = history.copy(loadingEarlier = true, earlierFailure = null))
            readHistory(threadId, historyRevision, cursor, pieces, scanFor = null, publish = true)
        }
    }

    fun updateDraft(text: String) {
        if (state.history.threadId == null) return
        states.value = state.copy(draft = text, sendFailure = null)
    }

    /** Starts one follow-up from the draft of the open session. */
    fun send() {
        scope.launch {
            val snapshot = state
            val threadId = snapshot.history.threadId
            if (threadId == null || !snapshot.canSend || sendInFlight) return@launch
            transmit(
                CodexPendingSend(ids.next(), threadId, snapshot.draft.trim(), clock.nowMs(), CodexSendPhase.SENDING),
                fromDraft = true
            )
        }
    }

    /** Sends the undelivered follow-up again under its original id, on request only. See [CodexState.canResendNow]. */
    fun resend() {
        scope.launch {
            val record = pending ?: return@launch
            if (record.phase != CodexSendPhase.NOT_DELIVERED || record.delivered || sendInFlight || expire()) return@launch
            if (!state.canResendNow) return@launch
            transmit(record.copy(phase = CodexSendPhase.SENDING), fromDraft = false)
        }
    }

    /** Asks the Mac what it recorded for the open follow-up. */
    fun checkDelivery() {
        scope.launch { check() }
    }

    /**
     * Drops a follow-up that is settled, never reached the Mac, expired, or
     * reached a Mac that no longer has its record. Nothing is sent.
     */
    fun discardSend() {
        scope.launch {
            if (state.send?.canDiscard != true) return@launch
            forget()
            states.value = state.copy(send = null)
        }
    }

    /**
     * Moves the text of a follow-up the Mac recorded as failed or interrupted back
     * to the draft. The next send gets a new id. An undelivered follow-up keeps its
     * id instead, because its first copy may still arrive.
     */
    fun editAgain() {
        scope.launch {
            val send = state.send ?: return@launch
            if (send.phase != CodexSendPhase.FAILED && send.phase != CodexSendPhase.INTERRUPTED) return@launch
            forget()
            restoreDraft(send.threadId, send.text)
            states.value = state.copy(send = null)
        }
    }

    /**
     * Removes a stored record that could not be read or attributed, after the
     * person checked the Mac. Then reads the store again. Sending stays blocked
     * until that read succeeds.
     */
    fun discardUnreadableRecord() {
        scope.launch {
            if (!state.recordUnreadable || state.recordDiscarding || pending != null) return@launch
            states.value = state.copy(recordDiscarding = true, storageFailed = false)
            // The clear waits behind earlier writes. Nothing else writes while the record is
            // unreadable and no follow-up is open, so the read below sees what the clear left.
            val cleared = CompletableDeferred<Boolean>()
            writes.send(Write(null, cleared))
            if (!cleared.await()) {
                states.value = state.copy(recordDiscarding = false, storageFailed = true)
                return@launch
            }
            val readable = restore()
            states.value = state.copy(recordDiscarding = false)
            if (readable && state.linked && state.send != null) check()
        }
    }

    fun close() {
        attachment?.detach()
        scope.cancel()
    }

    /** Reads the stored follow-up. Returns false when the store could not be read. */
    private suspend fun restore(): Boolean {
        val saved = try {
            store.load()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            states.value = state.copy(recordUnreadable = true)
            return false
        }
        states.value = state.copy(recordUnreadable = false)
        if (saved == null) return true
        // The app stopped before a reply arrived, so the outcome is open. An undelivered one is
        // checked again too, because the proof that it did arrive may not have reached the store.
        val phase = when (saved.phase) {
            CodexSendPhase.SENDING, CodexSendPhase.NOT_DELIVERED -> CodexSendPhase.DELIVERY_UNKNOWN
            else -> saved.phase
        }
        // A record stored before delivery was recorded shows it by a phase the Mac reported.
        val delivered = saved.delivered || rank(phase) > 0
        val record = saved.copy(phase = phase, delivered = delivered)
        pending = record
        position = Position()
        states.value = state.copy(
            send = CodexSendState(saved.operationId, saved.threadId, saved.text, phase, delivered = delivered)
        )
        if (record != saved) writes.trySend(Write(record, null))
        expire()
        return true
    }

    /** Marks an open follow-up older than the host's guarantee as expired. */
    private fun expire(): Boolean {
        val record = pending ?: return false
        if (record.phase == CodexSendPhase.EXPIRED) return true
        if (!record.phase.unresolved || clock.nowMs() - record.createdAtMs <= CODEX_PENDING_EXPIRY_MS) return false
        setPhase(CodexSendPhase.EXPIRED)
        return true
    }

    private fun onLink(available: Boolean) {
        val wasLinked = state.linked
        states.value = state.copy(linked = available)
        if (!available || wasLinked) return
        retrySave()
        scope.launch { loadStatus() }
        scope.launch { check() }
        val history = state.history
        if (history.threadId != null && history.phase == CodexPhase.ERROR) {
            val threadId = history.threadId
            scope.launch {
                val revision = ++historyRevision
                states.value = state.copy(history = CodexHistoryState(threadId, CodexPhase.LOADING))
                readHistory(threadId, revision, cursor = null, loaded = emptyList(), scanFor = null, publish = true)
            }
        }
    }

    private suspend fun loadStatus() {
        val revision = ++listRevision
        if (state.availability != CodexAvailability.READY) {
            states.value = state.copy(availability = CodexAvailability.CHECKING)
        }
        val reply = parseCodexObject(link.request("codex.status", "{}"))
        if (revision != listRevision) return
        val status = reply?.takeIf { it.failure() == null }?.let(::parseCodexStatus)
        val availability = when {
            reply == null -> CodexAvailability.OFFLINE
            status == null -> availabilityFor(reply.failure())
            status.enabled -> CodexAvailability.READY
            else -> CodexAvailability.DISABLED
        }
        if (availability != CodexAvailability.READY) {
            // A lost connection keeps the list on screen. A refusal from the Mac clears it.
            states.value = state.copy(
                availability = availability,
                sessions = if (availability == CodexAvailability.OFFLINE) state.sessions else CodexSessionsState()
            )
            return
        }
        val sessions = state.sessions
        states.value = state.copy(
            availability = availability,
            maxPromptBytes = status?.maxPromptBytes ?: DEFAULT_MAX_PROMPT_BYTES,
            sessions = sessions.copy(
                phase = if (sessions.sessions.isEmpty()) CodexPhase.LOADING else sessions.phase, failure = null
            )
        )
        val listed = parseCodexObject(link.request("codex.sessions.list", "{}"))
        if (revision != listRevision) return
        val page = listed?.takeIf { it.failure() == null }?.let(::parseCodexSessions)
        if (page == null) {
            val code = listed?.failure()
            val known = availabilityFor(code).takeIf { code == "codex_disabled" || code == "device_not_authorized" }
            states.value = state.copy(
                availability = known ?: state.availability,
                sessions = if (known != null) CodexSessionsState() else state.sessions.copy(
                    phase = if (state.sessions.sessions.isEmpty()) CodexPhase.ERROR else state.sessions.phase,
                    failure = code ?: NO_REPLY
                )
            )
        } else {
            states.value = state.copy(sessions = CodexSessionsState(
                phase = if (page.sessions.isEmpty()) CodexPhase.EMPTY else CodexPhase.READY,
                sessions = page.sessions, nextCursor = page.nextCursor
            ))
        }
    }

    private fun availabilityFor(code: String?): CodexAvailability = when (code) {
        "unsupported_request" -> CodexAvailability.UNSUPPORTED
        "device_not_authorized" -> CodexAvailability.UNAUTHORIZED
        "codex_disabled" -> CodexAvailability.DISABLED
        else -> CodexAvailability.ERROR
    }

    /**
     * Reads history pages, newest first. With [scanFor] it keeps paging until
     * that operation's message appears, the session's start, or [scanTurns]
     * turns. A page the Mac can no longer continue restarts the history from
     * the top once.
     */
    private suspend fun readHistory(
        threadId: String, revision: Long, cursor: String?, loaded: List<CodexPiece>, scanFor: String?, publish: Boolean,
        scanTurns: Int = SCAN_TURNS
    ): Scan {
        var next = cursor
        var all = loaded
        var pages = 0
        var restarted = false
        while (true) {
            val reply = parseCodexObject(link.request("codex.session.read", codexCursorFields(next, threadId)))
            if (publish && revision != historyRevision) return Scan.FAILED
            val failure = reply?.failure()
            if (failure == "cursor_expired" && !restarted) {
                restarted = true
                next = null
                all = emptyList()
                continue
            }
            val page = reply?.takeIf { failure == null }?.let(::parseCodexHistory)
            if (page == null) {
                if (publish) {
                    val history = state.history
                    val code = failure ?: NO_REPLY
                    states.value = state.copy(history = if (history.entries.isEmpty() && next == null) {
                        CodexHistoryState(threadId, CodexPhase.ERROR, failure = code)
                    } else {
                        history.copy(phase = CodexPhase.READY, loadingEarlier = false, earlierFailure = code)
                    })
                }
                return Scan.FAILED
            }
            all = all + page.pieces
            next = page.nextCursor
            pages++
            val found = scanFor != null && all.any { it.operationId == scanFor }
            val shown = state.send?.let { send -> send.threadId == threadId && all.any { it.operationId == send.operationId } }
            // The history proves delivery, not an outcome. Only a known outcome lets it replace the follow-up.
            if (shown == true) markDelivered(inHistory = true)
            if (publish) {
                pieces = all
                val entries = assembleCodexHistory(all)
                val send = state.send
                val settled = shown == true && send != null && send.phase.terminal
                if (settled) forget()
                states.value = state.copy(
                    history = CodexHistoryState(
                        threadId = threadId,
                        phase = if (entries.isEmpty() && next == null) CodexPhase.EMPTY else CodexPhase.READY,
                        entries = entries, nextCursor = next
                    ),
                    send = if (settled) null else send
                )
            }
            if (found) return Scan.FOUND
            val wanted = when {
                next == null -> false
                scanFor != null -> pages < SCAN_PAGES && all.mapTo(HashSet()) { it.turn }.size <= scanTurns
                else -> all.isEmpty() && pages < EMPTY_PAGES
            }
            if (!wanted) return when {
                scanFor == null -> Scan.FOUND
                next == null -> Scan.ABSENT
                else -> Scan.MISSING
            }
        }
    }

    private suspend fun transmit(record: CodexPendingSend, fromDraft: Boolean) {
        sendInFlight = true
        reconciliation?.cancel()
        val previous = pending
        pending = record
        position = Position()
        states.value = state.copy(
            send = CodexSendState(
                record.operationId, record.threadId, record.text, CodexSendPhase.SENDING, delivered = record.delivered
            ),
            sendFailure = null, storageFailed = false
        )
        // The record is on disk before the request can reach the connection.
        val stored = CompletableDeferred<Boolean>()
        writes.send(Write(record, stored))
        val saved = stored.await()
        // Proof of delivery may have arrived while the record was being stored.
        val proof = state.send?.takeIf { pending?.delivered == true && !record.delivered }
        if (!saved) {
            sendInFlight = false
            pending = previous
            states.value = state.copy(
                send = previous?.let { CodexSendState(it.operationId, it.threadId, it.text, it.phase, delivered = it.delivered) },
                storageFailed = true
            )
            if (proof != null && previous?.operationId == record.operationId) markDelivered(proof.inHistory)
            return
        }
        if (pending != record) {
            // Something changed the record while it was stored, so it is not written as it was.
            // The Mac is asked what it has instead.
            sendInFlight = false
            if (pending?.phase == CodexSendPhase.SENDING) {
                setPhase(CodexSendPhase.DELIVERY_UNKNOWN)
                if (state.linked) check()
            }
            return
        }
        val reply = parseCodexObject(link.request("codex.turn.send", codexSendFields(record)))
        sendInFlight = false
        if (pending?.operationId != record.operationId) return
        val refusal = reply?.failure()
        val operation = reply?.takeIf { refusal == null }?.let(::parseCodexOperation)
        when {
            refusal != null && pending?.delivered == true -> {
                // The Mac has no record of this id, yet an earlier copy reached it. Nothing is sent again.
                val known = availabilityFor(refusal).takeIf { refusal == "codex_disabled" || refusal == "device_not_authorized" }
                states.value = state.copy(availability = known ?: state.availability)
                setPhase(CodexSendPhase.DELIVERY_UNKNOWN, UNKNOWN_OPERATION)
            }
            refusal != null -> {
                // The Mac answered without recording the operation, so nothing ran.
                forget()
                if (!fromDraft) restoreDraft(record.threadId, record.text)
                val known = availabilityFor(refusal).takeIf { refusal == "codex_disabled" || refusal == "device_not_authorized" }
                states.value = state.copy(send = null, sendFailure = refusal, availability = known ?: state.availability)
            }
            operation == null -> {
                consumeDraft(record)
                // Events for this operation prove delivery even without the reply.
                if (state.send?.phase == CodexSendPhase.SENDING) setPhase(CodexSendPhase.DELIVERY_UNKNOWN)
                if (state.linked) check()
            }
            else -> {
                consumeDraft(record)
                adopt(operation)
            }
        }
    }

    private suspend fun check() {
        retrySave()
        val send = state.send ?: return
        if (pending == null || send.checking || sendInFlight || expire()) return
        if (send.phase == CodexSendPhase.NOT_DELIVERED || send.phase == CodexSendPhase.EXPIRED) return
        if (!state.linked) {
            states.value = state.copy(send = send.copy(checkFailed = true))
            return
        }
        states.value = state.copy(send = send.copy(checking = true, checkFailed = false))
        val reply = parseCodexObject(
            link.request("codex.turn.get", codexGetFields(send.operationId, position.lastSeq, position.epoch))
        )
        val current = state.send ?: return
        if (current.operationId != send.operationId) return
        val failure = reply?.failure()
        val operation = reply?.takeIf { failure == null }?.let(::parseCodexOperation)
        when {
            operation != null -> adopt(operation)
            failure == UNKNOWN_OPERATION && current.phase.terminal -> {
                // The outcome is already known. The session history settles the record.
                states.value = state.copy(send = current.copy(checking = false))
                reconcile()
            }
            failure == UNKNOWN_OPERATION && (current.delivered || current.inHistory) -> {
                // It reached the Mac, which no longer has its record, so the outcome is unknown.
                // Sending the same id again could run it twice. It stays open until the person
                // discards it or the Mac reports a state again.
                states.value = state.copy(send = current.copy(checking = false))
                setPhase(CodexSendPhase.DELIVERY_UNKNOWN, UNKNOWN_OPERATION)
                reconcile()
            }
            failure == UNKNOWN_OPERATION && current.phase == CodexSendPhase.DELIVERY_UNKNOWN -> {
                // The Mac's ledger can be lost while the session keeps the message. Only a read
                // of the whole session that does not show it either allows sending it again.
                states.value = state.copy(send = current.copy(error = UNKNOWN_OPERATION))
                val open = state.history.threadId == current.threadId
                val revision = if (open) ++historyRevision else historyRevision
                val scan = readHistory(
                    current.threadId, revision, cursor = null, loaded = emptyList(), scanFor = current.operationId,
                    publish = open, scanTurns = Int.MAX_VALUE
                )
                val after = state.send ?: return
                if (after.operationId != current.operationId) return
                if (scan == Scan.ABSENT && after.phase == CodexSendPhase.DELIVERY_UNKNOWN && !after.delivered) {
                    states.value = state.copy(send = after.copy(checking = false))
                    setPhase(CodexSendPhase.NOT_DELIVERED)
                } else {
                    // Shown in the session, read only in part, or not read: it stays locked.
                    states.value = state.copy(send = after.copy(checking = false, checkFailed = scan != Scan.FOUND))
                }
            }
            else -> {
                position.resyncing = false
                states.value = state.copy(
                    send = current.copy(checking = false, checkFailed = true),
                    availability = if (failure == "device_not_authorized") CodexAvailability.UNAUTHORIZED else state.availability
                )
            }
        }
    }

    private fun adopt(operation: CodexOperationReply) {
        markDelivered()
        val current = state.send ?: return
        var cleared = current
        if (position.epoch != null && position.epoch != operation.epoch) {
            // The Mac service restarted. Its sequence starts over and what was streamed is incomplete.
            position.lastSeq = 0
            cleared = current.copy(streamed = emptyList(), notices = emptyList())
        }
        position.epoch = operation.epoch
        position.resyncing = false
        if (operation.replayUnavailable && position.lastSeq < operation.lastSeq) {
            // The Mac cannot replay what this phone missed. The session history has it.
            position.lastSeq = operation.lastSeq
            cleared = cleared.copy(streamed = emptyList())
        }
        // Otherwise replayed events may still be on their way and are applied in order as they arrive.
        val reported = when (operation.state) {
            "accepted" -> CodexSendPhase.ACCEPTED
            "running" -> CodexSendPhase.RUNNING
            "completed" -> CodexSendPhase.COMPLETED
            "failed" -> CodexSendPhase.FAILED
            "interrupted" -> CodexSendPhase.INTERRUPTED
            else -> CodexSendPhase.DELIVERY_UNKNOWN
        }
        // An event already applied may be newer than the state this reply was built from.
        val ahead = rank(cleared.phase) > rank(reported)
        states.value = state.copy(send = cleared.copy(checking = false, checkFailed = reported == CodexSendPhase.DELIVERY_UNKNOWN))
        setPhase(if (ahead) cleared.phase else reported, if (ahead) cleared.error else operation.error)
        if (operation.replayUnavailable || state.send?.phase?.terminal == true) reconcile()
    }

    private fun rank(phase: CodexSendPhase): Int = when (phase) {
        CodexSendPhase.ACCEPTED -> 1
        CodexSendPhase.RUNNING -> 2
        CodexSendPhase.COMPLETED, CodexSendPhase.FAILED, CodexSendPhase.INTERRUPTED -> 3
        else -> 0
    }

    private fun onEvent(body: String) {
        val event = parseCodexEvent(body) ?: return
        val tracked = state.send ?: return
        if (event.operationId != tracked.operationId || tracked.phase == CodexSendPhase.EXPIRED) return
        // The Mac only sends this device events for operations it accepted.
        markDelivered()
        val current = state.send ?: return
        var send = current
        if (position.epoch != event.epoch) {
            if (position.epoch != null) send = send.copy(streamed = emptyList(), notices = emptyList())
            position.epoch = event.epoch
            position.lastSeq = 0
        }
        if (event.seq <= position.lastSeq) return
        if (event.seq != position.lastSeq + 1) {
            // Something in between is missing. Ask for a replay instead of guessing.
            states.value = state.copy(send = send)
            if (!position.resyncing) {
                position.resyncing = true
                scope.launch { check() }
            }
            return
        }
        position.lastSeq = event.seq
        when (event.kind) {
            "delta" -> {
                val itemId = event.itemId.orEmpty()
                val last = send.streamed.lastOrNull()
                val streamed = if (last != null && last.itemId == itemId) {
                    send.streamed.dropLast(1) + last.copy(text = last.text + event.text)
                } else {
                    send.streamed + CodexStreamMessage(itemId, event.text)
                }
                states.value = state.copy(send = send.copy(streamed = streamed))
            }
            "notice" -> states.value = state.copy(
                send = send.copy(notices = (send.notices + CodexNotice(event.notice.orEmpty(), event.text)).takeLast(MAX_NOTICES))
            )
            "state" -> {
                states.value = state.copy(send = send)
                when (event.state) {
                    "running" -> if (rank(send.phase) < 2) setPhase(CodexSendPhase.RUNNING)
                    "completed" -> setPhase(CodexSendPhase.COMPLETED)
                    "failed" -> setPhase(CodexSendPhase.FAILED, event.error)
                    "interrupted" -> setPhase(CodexSendPhase.INTERRUPTED, event.error)
                }
                if (state.send?.phase?.terminal == true) reconcile()
            }
            else -> states.value = state.copy(send = send)
        }
    }

    /**
     * Reads the session again from the top. Once the history shows this
     * follow-up, the history is the record and the pending copy goes away.
     */
    private fun reconcile() {
        val send = state.send ?: return
        reconciliation?.cancel()
        reconciliation = scope.launch {
            val open = state.history.threadId == send.threadId
            val revision = if (open) ++historyRevision else historyRevision
            val scan = readHistory(send.threadId, revision, cursor = null, loaded = emptyList(), scanFor = send.operationId, publish = open)
            val current = state.send
            if (current == null || current.operationId != send.operationId || scan == Scan.FAILED) return@launch
            when {
                scan == Scan.FOUND && current.phase.terminal -> {
                    forget()
                    states.value = state.copy(send = null)
                }
                scan == Scan.FOUND -> states.value = state.copy(send = current.copy(inHistory = true))
                // Nothing reached the session. The outcome stays on screen until dismissed.
                current.phase.terminal -> forget()
            }
        }
    }

    private fun setPhase(phase: CodexSendPhase, error: String? = null) {
        val record = pending ?: return
        val send = state.send ?: return
        states.value = state.copy(send = send.copy(phase = phase, error = error))
        if (record.phase == phase) return
        pending = record.copy(phase = phase)
        writes.trySend(Write(pending, null))
        // A list read while the follow-up ran still shows its session busy.
        if (phase.terminal && state.sessions.sessions.any { it.id == send.threadId && it.busy }) {
            scope.launch { loadStatus() }
        }
    }

    /**
     * Stores proof that the Mac got the open follow-up, so it is never sent
     * again under its id. One the phone had concluded never arrived becomes one
     * whose outcome the Mac can no longer tell.
     */
    private fun markDelivered(inHistory: Boolean = false) {
        val send = state.send ?: return
        var next = send.copy(delivered = true, inHistory = send.inHistory || inHistory)
        // NOT_DELIVERED only follows the Mac answering that it has no record of the id.
        if (send.phase == CodexSendPhase.NOT_DELIVERED) {
            next = next.copy(phase = CodexSendPhase.DELIVERY_UNKNOWN, error = UNKNOWN_OPERATION)
        }
        if (next != send) states.value = state.copy(send = next)
        val record = pending?.takeIf { it.operationId == send.operationId } ?: return
        if (!record.delivered || record.phase != next.phase) {
            pending = record.copy(phase = next.phase, delivered = true)
            writes.trySend(Write(pending, null))
        }
    }

    private fun retrySave() {
        if (unsaved) writes.trySend(Write(pending, null))
    }

    private fun forget() {
        if (pending == null) return
        pending = null
        writes.trySend(Write(null, null))
    }

    private fun keepDraft() {
        val threadId = state.history.threadId ?: return
        if (state.draft.isEmpty()) drafts.remove(threadId) else drafts[threadId] = state.draft
    }

    private fun consumeDraft(record: CodexPendingSend) {
        drafts.remove(record.threadId)
        if (state.history.threadId == record.threadId) {
            states.value = state.copy(draft = "", draftRevision = state.draftRevision + 1)
        }
    }

    private fun restoreDraft(threadId: String, text: String) {
        if (state.history.threadId == threadId) {
            if (state.draft.isBlank()) states.value = state.copy(draft = text, draftRevision = state.draftRevision + 1)
        } else if (drafts[threadId].isNullOrBlank()) {
            drafts[threadId] = text
        }
    }

    private companion object {
        const val NO_REPLY = "no_reply"
        const val SCAN_PAGES = 40
        const val SCAN_TURNS = 5
        const val EMPTY_PAGES = 20
        const val MAX_NOTICES = 20
    }
}
