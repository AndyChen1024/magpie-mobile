package com.andychen.magpie.shared.codex

import com.andychen.magpie.shared.codex.CodexHarness.Companion.operation
import com.andychen.magpie.shared.codex.CodexHarness.Companion.piece
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

private const val OP1 = "operation-000001"
private const val OP2 = "operation-000002"

@OptIn(ExperimentalCoroutinesApi::class)
class CodexControllerTest {
    @Test
    fun twoTapsWriteOneRequestAfterTheRecordIsStored() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.connect()
            mac.open()
            mac.controller.updateDraft("  follow-up  ")
            mac.controller.send()
            mac.controller.send()
            runCurrent()

            assertEquals(1, mac.written("codex.turn.send"))
            assertTrue(mac.journal.indexOf("save:SENDING") < mac.journal.indexOf("codex.turn.send"))
            assertEquals(CodexPendingSend(OP1, THREAD_A, "follow-up", mac.now, CodexSendPhase.SENDING), mac.stored)
            assertEquals(CodexSendPhase.SENDING, mac.send?.phase)
            assertFalse(mac.state.canSend)
            assertEquals("  follow-up  ", mac.state.draft)

            val request = mac.answer("codex.turn.send", operation(OP1, "accepted", extra = ""","duplicate":false"""))
            assertEquals("""{"operationId":"$OP1","threadId":"$THREAD_A","text":"follow-up"}""", request.fields)
            assertEquals(CodexSendPhase.ACCEPTED, mac.send?.phase)
            assertEquals("", mac.state.draft)
            assertEquals(CodexSendPhase.ACCEPTED, mac.stored?.phase)

            mac.event(OP1, "e1", 1, """"kind":"state","state":"running","turnId":"t1"""")
            mac.event(OP1, "e1", 2, """"kind":"delta","itemId":"m1","text":"Hel"""")
            mac.event(OP1, "e1", 3, """"kind":"notice","notice":"command","text":"ls"""")
            mac.event(OP1, "e1", 4, """"kind":"delta","itemId":"m1","text":"lo"""")
            mac.event(OP1, "e1", 5, """"kind":"delta","itemId":"m2","text":"Second"""")
            mac.event("operation-of-another-phone", "e1", 6, """"kind":"delta","itemId":"m9","text":"not mine"""")
            assertEquals(CodexSendPhase.RUNNING, mac.send?.phase)
            assertEquals(listOf(CodexStreamMessage("m1", "Hello"), CodexStreamMessage("m2", "Second")), mac.send?.streamed)
            assertEquals(listOf(CodexNotice("command", "ls")), mac.send?.notices)

            // The finished turn is read back from the session, and the session becomes the record.
            mac.event(OP1, "e1", 6, """"kind":"state","state":"completed"""")
            assertEquals(CodexSendPhase.COMPLETED, mac.send?.phase)
            val read = mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[
                ${piece("a1", "assistant", "HelloSecond")},
                ${piece("u1", "user", "follow-up", extra = ""","op":"$OP1"""")}]}""")
            assertEquals("""{"threadId":"$THREAD_A"}""", read.fields)
            assertNull(mac.send)
            assertNull(mac.stored)
            assertEquals(listOf("follow-up" to OP1, "HelloSecond" to null), mac.state.history.entries.map { it.text to it.operationId })
            assertEquals(1, mac.written("codex.turn.send"))
            mac.expectIdle()
        } finally {
            mac.close()
        }
    }

    @Test
    fun aLostReplyIsNeverResentAndTheMacIsAskedAfterReconnecting() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.connect()
            mac.open()
            mac.type("did this arrive?")
            assertEquals(1, mac.written("codex.turn.send"))

            mac.link(false)
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.send?.phase)
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.stored?.phase)
            assertEquals("", mac.state.draft)
            assertTrue(mac.send?.canCheck == true)
            assertFalse(mac.send?.canResend == true)
            mac.controller.resend()
            mac.controller.send()
            mac.controller.editAgain()
            mac.controller.discardSend()
            runCurrent()
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.send?.phase)

            // Reconnecting asks what the Mac recorded. The follow-up itself is not written again.
            mac.link(true)
            val check = mac.answer("codex.turn.get", null)
            assertEquals("""{"operationId":"$OP1","afterSeq":0}""", check.fields)
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.send?.phase)
            assertTrue(mac.send?.checkFailed == true)
            mac.answer("codex.status", CodexHarness.READY)
            mac.answer("codex.sessions.list", """{"sessions":[]}""")
            mac.expectIdle()

            // The Mac had started it: its events are replayed ahead of the reply.
            mac.controller.checkDelivery()
            runCurrent()
            mac.event(OP1, "e1", 1, """"kind":"state","state":"running"""")
            mac.event(OP1, "e1", 2, """"kind":"delta","itemId":"m1","text":"Yes."""")
            mac.answer("codex.turn.get", operation(OP1, "running", lastSeq = 2))
            assertEquals(CodexSendPhase.RUNNING, mac.send?.phase)
            assertEquals(listOf(CodexStreamMessage("m1", "Yes.")), mac.send?.streamed)
            assertEquals(CodexSendPhase.RUNNING, mac.stored?.phase)
            assertEquals(1, mac.written("codex.turn.send"))
            assertEquals(2, mac.written("codex.turn.get"))
        } finally {
            mac.close()
        }
    }

    @Test
    fun anOperationTheMacNeverSawIsResentOnlyOnRequestUnderTheSameId() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.connect()
            mac.open()
            mac.type("never arrived")
            mac.link(false)
            mac.link(true)
            mac.answer("codex.turn.get", """{"error":"unknown_operation"}""")
            mac.answer("codex.status", CodexHarness.READY)
            mac.answer("codex.sessions.list", """{"sessions":[]}""")
            // The Mac's answer alone is not enough: the whole session is read first.
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.send?.phase)
            assertFalse(mac.state.canResendNow)
            assertEquals("""{"threadId":"$THREAD_A"}""", mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[
                ${piece("a9", "assistant", "newer")}],"nextCursor":"c1"}""").fields)
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.send?.phase)
            assertEquals("""{"threadId":"$THREAD_A","cursor":"c1"}""", mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[
                ${piece("u0", "user", "older", extra = ""","op":"another-operation-id"""")}]}""").fields)
            assertEquals(CodexSendPhase.NOT_DELIVERED, mac.send?.phase)
            assertTrue(mac.state.canResendNow)
            assertEquals(CodexSendPhase.NOT_DELIVERED, mac.stored?.phase)

            // Nothing is written until the person decides, however often the connection returns.
            mac.link(false)
            mac.link(true)
            mac.answer("codex.status", CodexHarness.READY)
            mac.answer("codex.sessions.list", """{"sessions":[]}""")
            mac.controller.checkDelivery()
            mac.controller.editAgain()
            runCurrent()
            mac.expectIdle()
            assertEquals(1, mac.written("codex.turn.send"))
            assertEquals(1, mac.written("codex.turn.get"))
            assertEquals(CodexSendPhase.NOT_DELIVERED, mac.send?.phase)
            assertFalse(mac.state.canSend)

            mac.controller.resend()
            mac.controller.resend()
            runCurrent()
            assertEquals(2, mac.written("codex.turn.send"))
            val resent = mac.answer("codex.turn.send", operation(OP1, "accepted", extra = ""","duplicate":false"""))
            assertEquals("""{"operationId":"$OP1","threadId":"$THREAD_A","text":"never arrived"}""", resent.fields)
            assertEquals(CodexSendPhase.ACCEPTED, mac.send?.phase)
        } finally {
            mac.close()
        }
    }

    @Test
    fun anUndeliveredFollowUpCanBeDiscardedAndARefusedResendReturnsToTheDraft() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.connect()
            mac.open()
            mac.type("first")
            mac.link(false)
            mac.link(true)
            mac.answer("codex.turn.get", """{"error":"unknown_operation"}""")
            mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[]}""")
            mac.controller.resend()
            runCurrent()
            mac.answer("codex.turn.send", """{"error":"thread_busy"}""")
            assertNull(mac.send)
            assertNull(mac.stored)
            assertEquals("thread_busy", mac.state.sendFailure)
            assertEquals("first", mac.state.draft)

            mac.type("first")
            assertEquals("""{"operationId":"$OP2","threadId":"$THREAD_A","text":"first"}""", mac.calls.last().fields)
            mac.link(false)
            mac.link(true)
            mac.answer("codex.turn.get", """{"error":"unknown_operation"}""")
            mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[]}""")
            assertEquals(CodexSendPhase.NOT_DELIVERED, mac.send?.phase)
            mac.controller.discardSend()
            runCurrent()
            assertNull(mac.send)
            assertNull(mac.stored)
        } finally {
            mac.close()
        }
    }

    @Test
    fun anAppRestartRestoresTheOpenFollowUpAndReconcilesItFromHistory() = runTest {
        val saved = CodexPendingSend(OP1, THREAD_A, "sent before the app stopped", 1_800_000_000_000 - 60_000, CodexSendPhase.SENDING)
        val mac = CodexHarness(this, stored = saved)
        try {
            mac.controller.start()
            runCurrent()
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.send?.phase)
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.stored?.phase)
            assertEquals("sent before the app stopped", mac.send?.text)
            mac.expectIdle()

            mac.link(true)
            // The Mac restarted too: it kept the outcome but not the stream.
            mac.answer("codex.turn.get", operation(OP1, "completed", epoch = "e2", lastSeq = 0, extra = "").replace("complete\"", "unavailable\""))
            assertEquals(CodexSendPhase.COMPLETED, mac.send?.phase)
            // No session is open, yet the session of that follow-up is read to settle it.
            val read = mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[
                ${piece("a1", "assistant", "the answer")},
                ${piece("u1", "user", "sent before the app stopped", extra = ""","op":"$OP1"""")}]}""")
            assertEquals("""{"threadId":"$THREAD_A"}""", read.fields)
            assertNull(mac.send)
            assertNull(mac.stored)
            assertNull(mac.state.history.threadId)
            assertEquals(0, mac.written("codex.turn.send"))
        } finally {
            mac.close()
        }
    }

    @Test
    fun aFollowUpOlderThanTheGuaranteeExpiresAndCanOnlyBeDiscarded() = runTest {
        val old = CodexPendingSend(OP1, THREAD_A, "old", 1_800_000_000_000 - CODEX_PENDING_EXPIRY_MS - 1, CodexSendPhase.NOT_DELIVERED)
        val mac = CodexHarness(this, stored = old)
        try {
            mac.connect()
            assertEquals(CodexSendPhase.EXPIRED, mac.send?.phase)
            assertEquals(CodexSendPhase.EXPIRED, mac.stored?.phase)
            mac.open()
            mac.controller.resend()
            mac.controller.checkDelivery()
            mac.controller.editAgain()
            mac.type("new question")
            assertEquals(0, mac.written("codex.turn.send") + mac.written("codex.turn.get"))
            assertFalse(mac.state.canSend)

            mac.controller.discardSend()
            runCurrent()
            assertNull(mac.stored)
            assertTrue(mac.state.canSend)
        } finally {
            mac.close()
        }
    }

    @Test
    fun aRestartedMacDiscardsTheStreamAndTheHistoryReplacesIt() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.connect()
            mac.open()
            mac.type("question")
            mac.answer("codex.turn.send", operation(OP1, "accepted", extra = ""","duplicate":false"""))
            mac.event(OP1, "e1", 1, """"kind":"state","state":"running"""")
            mac.event(OP1, "e1", 2, """"kind":"delta","itemId":"m1","text":"stale partial"""")
            mac.link(false)
            assertEquals(CodexSendPhase.RUNNING, mac.send?.phase)

            mac.link(true)
            val check = mac.answer(
                "codex.turn.get",
                """{"operationId":"$OP1","threadId":"$THREAD_A","state":"interrupted","error":"host_restarted","lastSeq":0,"epoch":"e2","replay":"unavailable"}"""
            )
            assertEquals("""{"operationId":"$OP1","afterSeq":2,"epoch":"e1"}""", check.fields)
            assertEquals(CodexSendPhase.INTERRUPTED, mac.send?.phase)
            assertEquals("host_restarted", mac.send?.error)
            assertEquals(emptyList(), mac.send?.streamed)

            mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[
                ${piece("turn-1:status", "status", "", extra = ""","status":"interrupted"""")},
                ${piece("a1", "assistant", "what Codex had written")},
                ${piece("u1", "user", "question", extra = ""","op":"$OP1"""")}]}""")
            assertNull(mac.send)
            assertNull(mac.stored)
            assertEquals(
                listOf("question", "what Codex had written", ""),
                mac.state.history.entries.map { it.text }
            )
            assertEquals("interrupted", mac.state.history.entries.last().status)
            assertFalse(mac.state.history.entries.any { "stale" in it.text })
        } finally {
            mac.close()
        }
    }

    @Test
    fun eventsFromANewEpochRestartTheSequence() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.connect()
            mac.open()
            mac.type("question")
            mac.answer("codex.turn.send", operation(OP1, "accepted", extra = ""","duplicate":false"""))
            mac.event(OP1, "e1", 1, """"kind":"state","state":"running"""")
            mac.event(OP1, "e1", 2, """"kind":"delta","itemId":"m1","text":"old epoch"""")
            mac.event(OP1, "e2", 1, """"kind":"delta","itemId":"m1","text":"new epoch"""")
            assertEquals(listOf(CodexStreamMessage("m1", "new epoch")), mac.send?.streamed)
            mac.event(OP1, "e2", 1, """"kind":"delta","itemId":"m1","text":" repeated"""")
            assertEquals(listOf(CodexStreamMessage("m1", "new epoch")), mac.send?.streamed)
        } finally {
            mac.close()
        }
    }

    @Test
    fun duplicateAndOutOfOrderEventsAreNotApplied() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.connect()
            mac.open()
            mac.type("question")
            // Events may overtake the reply to the send.
            mac.event(OP1, "e1", 1, """"kind":"state","state":"running"""")
            mac.event(OP1, "e1", 2, """"kind":"delta","itemId":"m1","text":"A"""")
            mac.answer("codex.turn.send", operation(OP1, "accepted", extra = ""","duplicate":false"""))
            assertEquals(CodexSendPhase.RUNNING, mac.send?.phase)

            mac.event(OP1, "e1", 2, """"kind":"delta","itemId":"m1","text":"A"""")
            mac.event(OP1, "e1", 1, """"kind":"state","state":"running"""")
            assertEquals(listOf(CodexStreamMessage("m1", "A")), mac.send?.streamed)

            // A gap is not guessed at: the phone asks for a replay from what it has.
            mac.event(OP1, "e1", 4, """"kind":"delta","itemId":"m1","text":"C"""")
            mac.event(OP1, "e1", 5, """"kind":"delta","itemId":"m1","text":"D"""")
            assertEquals(listOf(CodexStreamMessage("m1", "A")), mac.send?.streamed)
            assertEquals(1, mac.written("codex.turn.get"))
            assertEquals("""{"operationId":"$OP1","afterSeq":2,"epoch":"e1"}""", mac.calls.single().fields)
            mac.event(OP1, "e1", 3, """"kind":"delta","itemId":"m1","text":"B"""")
            mac.event(OP1, "e1", 4, """"kind":"delta","itemId":"m1","text":"C"""")
            mac.event(OP1, "e1", 5, """"kind":"delta","itemId":"m1","text":"D"""")
            mac.answer("codex.turn.get", operation(OP1, "running", lastSeq = 5))
            assertEquals(listOf(CodexStreamMessage("m1", "ABCD")), mac.send?.streamed)
            assertEquals(CodexSendPhase.RUNNING, mac.send?.phase)
            mac.expectIdle()
        } finally {
            mac.close()
        }
    }

    @Test
    fun aReplyMayOvertakeTheEventsItReportsAndAnUnavailableReplayFallsBackToHistory() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.connect()
            mac.open()
            mac.type("question")
            mac.link(false)
            mac.link(true)
            // The reply names three events that have not been handled yet.
            mac.answer("codex.turn.get", operation(OP1, "running", lastSeq = 3))
            assertEquals(CodexSendPhase.RUNNING, mac.send?.phase)
            mac.event(OP1, "e1", 1, """"kind":"state","state":"running"""")
            mac.event(OP1, "e1", 2, """"kind":"delta","itemId":"m1","text":"one """")
            mac.event(OP1, "e1", 3, """"kind":"delta","itemId":"m1","text":"two"""")
            assertEquals(listOf(CodexStreamMessage("m1", "one two")), mac.send?.streamed)
            assertEquals(1, mac.written("codex.turn.get"))
            assertEquals(1, mac.written("codex.session.read"))

            // After the Mac drops its event log, the history is read instead and later events continue from there.
            mac.controller.checkDelivery()
            runCurrent()
            mac.answer("codex.turn.get", operation(OP1, "running", lastSeq = 9).replace("complete\"", "unavailable\""))
            assertEquals(emptyList(), mac.send?.streamed)
            mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[
                ${piece("u1", "user", "question", extra = ""","op":"$OP1"""")}]}""")
            assertEquals(CodexSendPhase.RUNNING, mac.send?.phase)
            assertTrue(mac.send?.inHistory == true)
            assertEquals(CodexSendPhase.RUNNING, mac.stored?.phase)
            mac.event(OP1, "e1", 9, """"kind":"delta","itemId":"m1","text":"already counted"""")
            mac.event(OP1, "e1", 10, """"kind":"delta","itemId":"m2","text":"three"""")
            assertEquals(listOf(CodexStreamMessage("m2", "three")), mac.send?.streamed)
        } finally {
            mac.close()
        }
    }

    @Test
    fun aRefusalMeansNothingRanAndTheDraftStays() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.connect()
            mac.open()
            mac.type("question")
            mac.answer("codex.turn.send", """{"error":"thread_busy"}""")
            assertNull(mac.send)
            assertNull(mac.stored)
            assertEquals("thread_busy", mac.state.sendFailure)
            assertEquals("question", mac.state.draft)
            assertTrue(mac.state.canSend)

            mac.controller.updateDraft("question again")
            assertNull(mac.state.sendFailure)
            mac.controller.send()
            runCurrent()
            assertEquals(OP2, mac.send?.operationId)
            mac.answer("codex.turn.send", """{"error":"codex_disabled"}""")
            assertEquals(CodexAvailability.DISABLED, mac.state.availability)
            assertEquals("question again", mac.state.draft)
            assertFalse(mac.state.canSend)

            // A record that cannot be stored is not sent at all.
            mac.controller.refresh()
            runCurrent()
            mac.answer("codex.status", CodexHarness.READY)
            mac.answer("codex.sessions.list", """{"sessions":[]}""")
            mac.failSaves = true
            mac.controller.send()
            runCurrent()
            assertTrue(mac.state.storageFailed)
            assertNull(mac.send)
            assertEquals(2, mac.written("codex.turn.send"))
            assertEquals("question again", mac.state.draft)
        } finally {
            mac.close()
        }
    }

    @Test
    fun aFollowUpTheMacRecordedAsNotDeliveredNeedsANewId() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.connect()
            mac.open()
            mac.type("question")
            mac.answer("codex.turn.send", operation(OP1, "accepted", extra = ""","duplicate":false"""))
            mac.event(OP1, "e1", 1, """"kind":"state","state":"failed","error":"not_delivered"""")
            assertEquals(CodexSendPhase.FAILED, mac.send?.phase)
            // The session has no trace of it, so the outcome stays visible.
            mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[${piece("a0", "assistant", "earlier")}]}""")
            assertEquals(CodexSendPhase.FAILED, mac.send?.phase)
            assertEquals("not_delivered", mac.send?.error)
            assertNull(mac.stored)
            assertTrue(mac.send?.canEditAgain == true)
            assertFalse(mac.send?.canResend == true)
            mac.controller.resend()
            runCurrent()
            assertEquals(1, mac.written("codex.turn.send"))

            mac.controller.editAgain()
            runCurrent()
            assertNull(mac.send)
            assertEquals("question", mac.state.draft)
            mac.controller.send()
            runCurrent()
            assertEquals(OP2, mac.send?.operationId)
            assertEquals("""{"operationId":"$OP2","threadId":"$THREAD_A","text":"question"}""", mac.calls.last().fields)
        } finally {
            mac.close()
        }
    }

    @Test
    fun historyJoinsPartsAcrossPagesAndStartsOverWhenTheCursorExpires() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.connect()
            mac.controller.openSession(THREAD_A)
            runCurrent()
            assertEquals(CodexPhase.LOADING, mac.state.history.phase)
            // An empty page with a cursor is followed straight away.
            assertEquals("""{"threadId":"$THREAD_A"}""", mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[],"nextCursor":"c0"}""").fields)
            mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[
                ${piece("a2", "assistant", "tail.", part = 2, parts = 3)},
                ${piece("a2", "assistant", "middle, ", part = 1, parts = 3)}],"nextCursor":"c1"}""")
            assertEquals(listOf(CodexEntry("a2", "turn-a2", CodexEntryKind.ASSISTANT, "middle, tail.", partial = true)), mac.state.history.entries)

            mac.controller.loadEarlier()
            mac.controller.loadEarlier()
            runCurrent()
            assertEquals(3, mac.written("codex.session.read"))
            assertEquals("""{"threadId":"$THREAD_A","cursor":"c1"}""", mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[
                ${piece("a2", "assistant", "Head, ", part = 0, parts = 3)},
                ${piece("c1", "activity", "ls", extra = ""","activity":"command"""")},
                ${piece("u2", "user", "second")}],"nextCursor":"c2"}""").fields)
            assertEquals(
                listOf("second" to CodexEntryKind.USER, "ls" to CodexEntryKind.ACTIVITY, "Head, middle, tail." to CodexEntryKind.ASSISTANT),
                mac.state.history.entries.map { it.text to it.kind }
            )
            assertFalse(mac.state.history.entries.last().partial)
            assertEquals("command", mac.state.history.entries[1].activity)

            // The Mac dropped that snapshot: start again from the newest page.
            mac.controller.loadEarlier()
            runCurrent()
            mac.answer("codex.session.read", """{"error":"cursor_expired"}""")
            assertEquals("""{"threadId":"$THREAD_A"}""", mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[
                ${piece("a3", "assistant", "newest")}],"nextCursor":"d1"}""").fields)
            assertEquals(listOf("newest"), mac.state.history.entries.map { it.text })
            assertEquals("d1", mac.state.history.nextCursor)

            // A failed older page keeps what is shown.
            mac.controller.loadEarlier()
            runCurrent()
            mac.answer("codex.session.read", """{"error":"agent_timeout"}""")
            assertEquals(listOf("newest"), mac.state.history.entries.map { it.text })
            assertEquals("agent_timeout", mac.state.history.earlierFailure)

            mac.controller.openSession(THREAD_B)
            runCurrent()
            mac.answer("codex.session.read", """{"error":"thread_not_found"}""")
            assertEquals(CodexPhase.ERROR, mac.state.history.phase)
            assertEquals("thread_not_found", mac.state.history.failure)
        } finally {
            mac.close()
        }
    }

    @Test
    fun aLateHistoryPageForAnotherSessionIsIgnoredAndDraftsStayWithTheirSession() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.connect()
            mac.controller.openSession(THREAD_A)
            runCurrent()
            mac.controller.updateDraft("draft for A")
            val late = mac.calls.removeFirst()
            mac.controller.openSession(THREAD_B)
            runCurrent()
            assertEquals("", mac.state.draft)
            mac.answer("codex.session.read", """{"threadId":"$THREAD_B","entries":[${piece("b1", "assistant", "from B")}]}""")
            late.result.resumeWith(Result.success("""{"threadId":"$THREAD_A","entries":[${piece("a1", "assistant", "from A")}]}"""))
            runCurrent()
            assertEquals(THREAD_B, mac.state.history.threadId)
            assertEquals(listOf("from B"), mac.state.history.entries.map { it.text })

            mac.controller.closeSession()
            mac.controller.openSession(THREAD_A)
            runCurrent()
            assertEquals("draft for A", mac.state.draft)
        } finally {
            mac.close()
        }
    }

    @Test
    fun availabilityFollowsTheMacAndSessionPagesDoNotRepeat() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.controller.start()
            runCurrent()
            assertEquals(CodexAvailability.UNKNOWN, mac.state.availability)
            mac.link(true)
            assertEquals(CodexAvailability.CHECKING, mac.state.availability)
            mac.answer("codex.status", """{"error":"unsupported_request"}""")
            assertEquals(CodexAvailability.UNSUPPORTED, mac.state.availability)
            mac.expectIdle()

            for ((reply, expected) in listOf(
                """{"error":"device_not_authorized"}""" to CodexAvailability.UNAUTHORIZED,
                """{"protocol":1,"enabled":false,"readOnly":true}""" to CodexAvailability.DISABLED,
                "not json" to CodexAvailability.OFFLINE,
                """{"error":"operation_failed"}""" to CodexAvailability.ERROR
            )) {
                mac.controller.refresh()
                runCurrent()
                mac.answer("codex.status", reply)
                assertEquals(expected, mac.state.availability)
            }

            mac.controller.refresh()
            runCurrent()
            mac.answer("codex.status", """{"protocol":1,"enabled":true,"maxPromptBytes":10}""")
            assertEquals(CodexPhase.LOADING, mac.state.sessions.phase)
            val first = """{"id":"$THREAD_A","title":"A","cwd":"~/a","updatedAt":2,"busy":true}"""
            mac.answer("codex.sessions.list", """{"sessions":[$first,{"title":"no id"}],"nextCursor":"n1"}""")
            assertEquals(listOf(CodexSession(THREAD_A, "A", "~/a", 2, true)), mac.state.sessions.sessions)

            mac.controller.loadMoreSessions()
            mac.controller.loadMoreSessions()
            runCurrent()
            assertEquals("""{"cursor":"n1"}""", mac.answer("codex.sessions.list", """{"sessions":[$first,{"id":"$THREAD_B"}]}""").fields)
            assertEquals(listOf(THREAD_A, THREAD_B), mac.state.sessions.sessions.map { it.id })
            assertNull(mac.state.sessions.nextCursor)
            mac.expectIdle()

            // The Mac's limit applies to the draft in bytes. A is listed busy, so B is used.
            mac.open(THREAD_B)
            mac.controller.updateDraft("十个字节以上的草稿")
            assertTrue(mac.state.draftTooLong)
            assertFalse(mac.state.canSend)
            mac.controller.updateDraft("short")
            assertTrue(mac.state.canSend)

            mac.controller.refresh()
            runCurrent()
            mac.answer("codex.status", CodexHarness.READY)
            mac.answer("codex.sessions.list", """{"error":"codex_unavailable"}""")
            assertEquals("codex_unavailable", mac.state.sessions.failure)
            assertEquals(2, mac.state.sessions.sessions.size)

            mac.link(false)
            assertFalse(mac.state.linked)
            assertFalse(mac.state.canSend)
            assertEquals(2, mac.state.sessions.sessions.size)
        } finally {
            mac.close()
        }
    }

    @Test
    fun aRevokedPhoneKeepsItsOpenFollowUpAndIsToldToPairAgain() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.connect()
            mac.open()
            mac.type("question")
            mac.link(false)
            mac.link(true)
            mac.answer("codex.turn.get", """{"error":"device_not_authorized"}""")
            assertEquals(CodexAvailability.UNAUTHORIZED, mac.state.availability)
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.send?.phase)
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.stored?.phase)
            assertEquals(1, mac.written("codex.turn.send"))
        } finally {
            mac.close()
        }
    }

    @Test
    fun historyThatShowsTheFollowUpOverrulesAnUnknownOperationAndNothingIsResent() = runTest {
        val mac = CodexHarness(this)
        val shown = """{"threadId":"$THREAD_A","entries":[${piece("u1", "user", "hello", extra = ""","op":"$OP1"""")}]}"""
        try {
            mac.connect()
            mac.open()
            mac.type("hello")
            mac.link(false)
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.send?.phase)
            mac.link(true)
            // The history arrives before the Mac answers the delivery check.
            mac.controller.closeSession()
            mac.controller.openSession(THREAD_A)
            runCurrent()
            mac.answer("codex.session.read", shown)
            assertTrue(mac.send?.inHistory == true)
            assertTrue(mac.send?.delivered == true)
            assertEquals(CodexPendingSend(OP1, THREAD_A, "hello", mac.now, CodexSendPhase.DELIVERY_UNKNOWN, delivered = true), mac.stored)

            // Delivery is proven, the outcome is not. The follow-up stays open and is never resent.
            mac.answer("codex.turn.get", """{"error":"unknown_operation"}""")
            val send = assertNotNull(mac.send)
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, send.phase)
            assertTrue(send.forgottenByMac)
            assertFalse(send.canResend)
            assertFalse(send.canEditAgain)
            assertTrue(send.canDiscard)
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.stored?.phase)
            assertTrue(mac.stored?.delivered == true)
            mac.answer("codex.session.read", shown)
            assertEquals(1, mac.state.history.entries.count { it.operationId == OP1 })
            assertTrue(mac.send?.forgottenByMac == true)

            mac.controller.updateDraft("next question")
            assertFalse(mac.state.canSend)
            mac.controller.resend()
            mac.controller.send()
            runCurrent()
            assertEquals(1, mac.written("codex.turn.send"))

            // Only the person's decision settles it.
            mac.controller.discardSend()
            runCurrent()
            assertNull(mac.send)
            assertNull(mac.stored)
            assertTrue(mac.state.canSend)
        } finally {
            mac.close()
        }
    }

    @Test
    fun aFollowUpThoughtUndeliveredThatAppearsInHistoryIsNeverResent() = runTest {
        val shown = """{"threadId":"$THREAD_A","entries":[${piece("u1", "user", "arrived late", extra = ""","op":"$OP1"""")}]}"""
        val mac = CodexHarness(this)
        var kept: CodexPendingSend? = null
        try {
            mac.connect()
            mac.open()
            mac.type("arrived late")
            mac.link(false)
            mac.link(true)
            mac.answer("codex.turn.get", """{"error":"unknown_operation"}""")
            mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[]}""")
            assertEquals(CodexSendPhase.NOT_DELIVERED, mac.send?.phase)
            assertTrue(mac.send?.canResend == true)

            mac.controller.closeSession()
            mac.controller.openSession(THREAD_A)
            runCurrent()
            mac.answer("codex.session.read", shown)
            val send = assertNotNull(mac.send)
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, send.phase)
            assertTrue(send.forgottenByMac)
            assertFalse(send.canResend)
            assertTrue(send.canDiscard)
            val stored = assertNotNull(mac.stored)
            kept = stored
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, stored.phase)
            assertTrue(stored.delivered)
            mac.controller.resend()
            runCurrent()
            assertEquals(1, mac.written("codex.turn.send"))
        } finally {
            mac.close()
        }

        // After a restart only the stored record knows what the history showed.
        val restarted = CodexHarness(this, stored = assertNotNull(kept))
        try {
            restarted.connect()
            assertTrue(restarted.send?.delivered == true)
            assertFalse(restarted.send?.inHistory == true)
            restarted.answer("codex.turn.get", """{"error":"unknown_operation"}""")
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, restarted.send?.phase)
            assertTrue(restarted.send?.forgottenByMac == true)
            assertFalse(restarted.send?.canResend == true)
            assertEquals(kept, restarted.stored)
            restarted.answer("codex.session.read", shown)
            assertTrue(restarted.send?.inHistory == true)
            restarted.controller.resend()
            runCurrent()
            assertEquals(0, restarted.written("codex.turn.send"))
            restarted.expectIdle()
        } finally {
            restarted.close()
        }
    }

    @Test
    fun anAcknowledgedFollowUpTheMacLaterForgetsStaysOpenUntilAnOutcomeIsKnown() = runTest {
        val mac = CodexHarness(this)
        try {
            mac.connect()
            mac.open()
            mac.type("question")
            mac.answer("codex.turn.send", operation(OP1, "accepted", extra = ""","duplicate":false"""))
            assertTrue(mac.stored?.delivered == true)
            mac.link(false)
            mac.link(true)
            // An unknown operation is no outcome. It used to be shown as failed, which let new follow-ups start.
            mac.answer("codex.turn.get", """{"error":"unknown_operation"}""")
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.send?.phase)
            assertTrue(mac.send?.forgottenByMac == true)
            assertFalse(mac.send?.canEditAgain == true)
            assertFalse(mac.send?.canResend == true)
            mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[
                ${piece("turn-u1:status", "status", "", extra = ""","status":"inProgress"""")},
                ${piece("u1", "user", "question", extra = ""","op":"$OP1"""")}]}""")
            assertTrue(mac.send?.inHistory == true)
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.stored?.phase)
            mac.controller.updateDraft("another")
            assertFalse(mac.state.canSend)

            // The Mac reporting a state again settles it the usual way.
            mac.controller.checkDelivery()
            runCurrent()
            mac.answer("codex.turn.get", operation(OP1, "completed"))
            assertEquals(CodexSendPhase.COMPLETED, mac.send?.phase)
            mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[
                ${piece("a1", "assistant", "answer")},
                ${piece("u1", "user", "question", extra = ""","op":"$OP1"""")}]}""")
            assertNull(mac.send)
            assertNull(mac.stored)
            assertTrue(mac.state.canSend)
            assertEquals(1, mac.written("codex.turn.send"))
        } finally {
            mac.close()
        }
    }

    @Test
    fun aResendWaitingOnStorageIsNotWrittenOnceTheHistoryShowsTheFirstCopy() = runTest {
        val mac = CodexHarness(this)
        val shown = """{"threadId":"$THREAD_A","entries":[${piece("u1", "user", "slow disk", extra = ""","op":"$OP1"""")}]}"""
        try {
            mac.connect()
            mac.open()
            mac.type("slow disk")
            mac.link(false)
            mac.link(true)
            mac.answer("codex.turn.get", """{"error":"unknown_operation"}""")
            mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[]}""")
            mac.answer("codex.status", CodexHarness.READY)
            mac.answer("codex.sessions.list", """{"sessions":[]}""")
            assertTrue(mac.send?.canResend == true)

            mac.holds += "save"
            mac.controller.resend()
            runCurrent()
            assertEquals(1, mac.waiting("save"))
            assertEquals(CodexSendPhase.SENDING, mac.send?.phase)
            // While the record is being stored, the history shows the first copy arrived.
            mac.controller.closeSession()
            mac.controller.openSession(THREAD_A)
            runCurrent()
            mac.answer("codex.session.read", shown)
            assertTrue(mac.send?.delivered == true)
            mac.holds.clear()
            mac.release("save")

            assertEquals(1, mac.written("codex.turn.send"))
            // The Mac is asked instead, and the record is never written to the connection again.
            mac.answer("codex.turn.get", """{"error":"unknown_operation"}""")
            assertTrue(mac.send?.forgottenByMac == true)
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, mac.stored?.phase)
            assertTrue(mac.stored?.delivered == true)
            mac.answer("codex.session.read", shown)
            mac.controller.resend()
            runCurrent()
            assertEquals(1, mac.written("codex.turn.send"))
            mac.expectIdle()
        } finally {
            mac.close()
        }
    }

    @Test
    fun aSessionTheMacListsAsBusyTakesNoFollowUpWhileOtherSessionsDo() = runTest {
        val mac = CodexHarness(this)
        val busyA = """{"id":"$THREAD_A","title":"A","cwd":"~/a","updatedAt":2,"busy":true}"""
        val idleA = busyA.replace("true", "false")
        val idleB = """{"id":"$THREAD_B","title":"B","cwd":"~/b","updatedAt":1,"busy":false}"""
        val busyB = idleB.replace("false", "true")
        try {
            mac.connect("$busyA,$idleB")
            mac.open(THREAD_A)
            mac.controller.updateDraft("wait for it")
            assertEquals("wait for it", mac.state.draft)
            assertTrue(mac.state.openThreadBusy)
            assertFalse(mac.state.canSend)
            mac.controller.send()
            runCurrent()
            assertEquals(0, mac.written("codex.turn.send"))

            // Another session is not held up by it, and the Mac's own refusal still keeps the draft.
            mac.open(THREAD_B)
            assertFalse(mac.state.openThreadBusy)
            mac.type("question for B")
            assertEquals(1, mac.written("codex.turn.send"))
            mac.answer("codex.turn.send", """{"error":"thread_busy"}""")
            assertNull(mac.send)
            assertEquals("thread_busy", mac.state.sendFailure)
            assertEquals("question for B", mac.state.draft)

            // A list read while the follow-up runs shows its session busy, so it is read again once it finishes.
            mac.controller.send()
            runCurrent()
            mac.answer("codex.turn.send", operation(OP2, "accepted", extra = ""","duplicate":false"""))
            mac.controller.refresh()
            runCurrent()
            mac.answer("codex.status", CodexHarness.READY)
            mac.answer("codex.sessions.list", """{"sessions":[$busyA,$busyB]}""")
            assertTrue(mac.state.openThreadBusy)
            mac.event(OP2, "e1", 1, """"kind":"state","state":"completed"""")
            mac.answer("codex.status", CodexHarness.READY)
            mac.answer("codex.sessions.list", """{"sessions":[$busyA,$idleB]}""")
            mac.answer("codex.session.read", """{"threadId":"$THREAD_B","entries":[
                ${piece("u2", "user", "question for B", extra = ""","op":"$OP2"""")}]}""")
            assertNull(mac.send)
            assertFalse(mac.state.openThreadBusy)
            mac.controller.updateDraft("next for B")
            assertTrue(mac.state.canSend)

            // Once the Mac lists the first session as idle, its kept draft can go.
            mac.controller.refresh()
            runCurrent()
            mac.answer("codex.status", CodexHarness.READY)
            mac.answer("codex.sessions.list", """{"sessions":[$idleA,$idleB]}""")
            mac.open(THREAD_A)
            assertEquals("wait for it", mac.state.draft)
            assertTrue(mac.state.canSend)
            mac.expectIdle()
        } finally {
            mac.close()
        }
    }

    @Test
    fun anUnreadableRecordBlocksNewFollowUpsUntilItIsRemoved() = runTest {
        val mac = CodexHarness(this)
        mac.failLoad = true
        try {
            mac.connect()
            mac.open()
            assertTrue(mac.state.recordUnreadable)
            assertFalse(mac.state.storageFailed)
            mac.type("must wait")
            assertFalse(mac.state.canSend)
            assertEquals(0, mac.written("codex.turn.send"))
            assertNull(mac.stored)

            // A failed removal keeps the block and says so.
            mac.failClear = true
            mac.controller.discardUnreadableRecord()
            runCurrent()
            assertTrue(mac.state.storageFailed)
            assertTrue(mac.state.recordUnreadable)
            assertFalse(mac.state.recordDiscarding)
            mac.failClear = false

            // One tap holds everything until the store is read again. Repeated taps add nothing.
            mac.holds += "clear"
            mac.holds += "load"
            mac.controller.discardUnreadableRecord()
            mac.controller.discardUnreadableRecord()
            runCurrent()
            assertTrue(mac.state.recordDiscarding)
            assertFalse(mac.state.storageFailed)
            assertEquals(1, mac.waiting("clear"))
            mac.release("clear")
            assertEquals(1, mac.waiting("load"))
            mac.controller.discardUnreadableRecord()
            runCurrent()
            assertEquals(0, mac.waiting("clear"))
            assertTrue(mac.state.recordUnreadable)
            assertTrue(mac.state.recordDiscarding)
            assertFalse(mac.state.canSend)
            // The store is still unreadable, so the block stays and removal can be tried again.
            mac.release("load")
            assertTrue(mac.state.recordUnreadable)
            assertFalse(mac.state.recordDiscarding)
            assertFalse(mac.state.canSend)

            mac.holds.clear()
            mac.failLoad = false
            mac.controller.discardUnreadableRecord()
            runCurrent()
            assertFalse(mac.state.recordUnreadable)
            assertFalse(mac.state.recordDiscarding)
            assertEquals(listOf("clear", "load"), mac.journal.takeLast(2))
            assertTrue(mac.state.canSend)
            mac.controller.send()
            runCurrent()
            assertEquals(1, mac.written("codex.turn.send"))

            // A late tap finds a readable record and leaves it alone.
            mac.controller.discardUnreadableRecord()
            runCurrent()
            assertEquals(2, mac.written("clear"))
            assertEquals(OP1, mac.stored?.operationId)
        } finally {
            mac.close()
        }
    }

    @Test
    fun proofOfDeliveryTheStoreRefusedKeepsTheLockAndARestartChecksAgain() = runTest {
        val shown = """{"threadId":"$THREAD_A","entries":[${piece("u1", "user", "lost proof", extra = ""","op":"$OP1"""")}]}"""
        val unknown = """{"error":"unknown_operation"}"""
        val mac = CodexHarness(this)
        var disk: CodexPendingSend? = null
        try {
            mac.connect()
            mac.open()
            mac.type("lost proof")
            mac.link(false)
            mac.link(true)
            mac.answer("codex.turn.get", unknown)
            mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[]}""")
            mac.answer("codex.status", CodexHarness.READY)
            mac.answer("codex.sessions.list", """{"sessions":[]}""")
            assertTrue(mac.state.canResendNow)

            // The history then shows it arrived, but the store refuses to record that.
            mac.failSaves = true
            mac.controller.closeSession()
            mac.controller.openSession(THREAD_A)
            runCurrent()
            mac.answer("codex.session.read", shown)
            assertTrue(mac.state.storageFailed)
            disk = assertNotNull(mac.stored)
            assertEquals(CodexSendPhase.NOT_DELIVERED, disk.phase)
            assertFalse(disk.delivered)
            // In this run the proof stays in memory and keeps everything locked.
            assertTrue(mac.send?.forgottenByMac == true)
            assertFalse(mac.state.canResendNow)
            mac.controller.updateDraft("next")
            assertFalse(mac.state.canSend)
            mac.controller.resend()
            runCurrent()
            assertEquals(1, mac.written("codex.turn.send"))

            // It is written again when the connection returns.
            mac.failSaves = false
            mac.link(false)
            mac.link(true)
            assertEquals(CodexPendingSend(OP1, THREAD_A, "lost proof", mac.now, CodexSendPhase.DELIVERY_UNKNOWN, delivered = true), mac.stored)
            assertFalse(mac.state.storageFailed)
        } finally {
            mac.close()
        }

        // A restart that finds the old record checks it again before it can go out.
        val restarted = CodexHarness(this, stored = assertNotNull(disk))
        try {
            restarted.controller.start()
            runCurrent()
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, restarted.send?.phase)
            assertFalse(restarted.send?.canResend == true)
            assertFalse(restarted.send?.canDiscard == true)
            restarted.controller.checkDelivery()
            runCurrent()
            assertTrue(restarted.send?.checkFailed == true)
            restarted.expectIdle()

            // A lost reply keeps it locked.
            restarted.link(true)
            restarted.answer("codex.turn.get", null)
            restarted.answer("codex.status", CodexHarness.READY)
            restarted.answer("codex.sessions.list", """{"sessions":[]}""")
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, restarted.send?.phase)
            assertTrue(restarted.send?.checkFailed == true)

            // So does an unknown operation whose session cannot be read, or not to its start.
            restarted.controller.checkDelivery()
            runCurrent()
            restarted.answer("codex.turn.get", unknown)
            restarted.answer("codex.session.read", """{"error":"agent_timeout"}""")
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, restarted.send?.phase)
            assertTrue(restarted.send?.checkFailed == true)
            assertTrue(restarted.send?.canDiscard == true)
            restarted.controller.checkDelivery()
            runCurrent()
            restarted.answer("codex.turn.get", unknown)
            repeat(40) {
                restarted.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[${piece("a$it", "assistant", "page $it")}],"nextCursor":"c$it"}""")
            }
            restarted.expectIdle()
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, restarted.send?.phase)
            assertTrue(restarted.send?.checkFailed == true)
            assertFalse(restarted.state.canResendNow)
            restarted.controller.resend()
            runCurrent()

            // The session shows it arrived, so it can never go out again.
            restarted.controller.checkDelivery()
            runCurrent()
            restarted.answer("codex.turn.get", unknown)
            restarted.answer("codex.session.read", shown)
            assertTrue(restarted.send?.forgottenByMac == true)
            assertFalse(restarted.send?.checkFailed == true)
            assertTrue(restarted.stored?.delivered == true)
            assertEquals(0, restarted.written("codex.turn.send"))
            restarted.expectIdle()
        } finally {
            restarted.close()
        }
    }

    @Test
    fun anUndeliveredFollowUpIsNotResentWhileTheMacListsItsSessionAsBusy() = runTest {
        val mac = CodexHarness(this)
        val busyA = """{"id":"$THREAD_A","title":"A","cwd":"~/a","updatedAt":2,"busy":true}"""
        val idleA = busyA.replace("true", "false")
        val idleB = """{"id":"$THREAD_B","title":"B","cwd":"~/b","updatedAt":1,"busy":false}"""
        val busyB = idleB.replace("false", "true")
        try {
            mac.connect("$idleA,$idleB")
            mac.open(THREAD_A)
            mac.type("busy later")
            mac.link(false)
            mac.link(true)
            mac.answer("codex.turn.get", """{"error":"unknown_operation"}""")
            mac.answer("codex.session.read", """{"threadId":"$THREAD_A","entries":[]}""")
            mac.answer("codex.status", CodexHarness.READY)
            mac.answer("codex.sessions.list", """{"sessions":[$busyA,$idleB]}""")
            assertEquals(CodexSendPhase.NOT_DELIVERED, mac.send?.phase)
            assertTrue(mac.send?.canResend == true)
            assertTrue(mac.state.resendThreadBusy)
            assertFalse(mac.state.canResendNow)
            mac.controller.resend()
            runCurrent()
            assertEquals(1, mac.written("codex.turn.send"))

            // Its own session counts, not the open one.
            mac.open(THREAD_B)
            assertFalse(mac.state.openThreadBusy)
            assertTrue(mac.state.resendThreadBusy)
            mac.controller.resend()
            runCurrent()
            assertEquals(1, mac.written("codex.turn.send"))
            mac.controller.refresh()
            runCurrent()
            mac.answer("codex.status", CodexHarness.READY)
            mac.answer("codex.sessions.list", """{"sessions":[$idleA,$busyB]}""")
            assertTrue(mac.state.openThreadBusy)
            assertFalse(mac.state.resendThreadBusy)
            assertTrue(mac.state.canResendNow)
            mac.controller.resend()
            runCurrent()
            assertEquals(2, mac.written("codex.turn.send"))
            val resent = mac.answer("codex.turn.send", operation(OP1, "accepted", extra = ""","duplicate":false"""))
            assertEquals("""{"operationId":"$OP1","threadId":"$THREAD_A","text":"busy later"}""", resent.fields)
        } finally {
            mac.close()
        }
    }
}
