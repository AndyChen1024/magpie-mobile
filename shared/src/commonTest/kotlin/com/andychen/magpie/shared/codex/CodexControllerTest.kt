package com.andychen.magpie.shared.codex

import com.andychen.magpie.shared.codex.CodexHarness.Companion.operation
import com.andychen.magpie.shared.codex.CodexHarness.Companion.piece
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
            assertEquals(CodexSendPhase.NOT_DELIVERED, mac.send?.phase)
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

            // The Mac's limit applies to the draft in bytes.
            mac.open()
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
}
