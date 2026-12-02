package com.andychen.magpie.shared.codex

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CodexProtocolTest {
    @Test
    fun aPendingFollowUpSurvivesStorageAndUnknownRecordsAreRejected() {
        val pending = CodexPendingSend("operation-000001", THREAD_A, "多行 \"追问\"\n🙂", 1_795_682_862_000, CodexSendPhase.NOT_DELIVERED)
        assertEquals(pending, decodeCodexPendingSend(pending.encode()))
        assertNull(decodeCodexPendingSend("not json"))
        assertNull(decodeCodexPendingSend(pending.encode().replace("\"v\":1", "\"v\":2")))
        assertNull(decodeCodexPendingSend(pending.encode().replace("NOT_DELIVERED", "LATER_PHASE")))
    }

    @Test
    fun anOperationReplyWithAnOutcomeIsNotARefusal() {
        val outcome = parseCodexObject("""{"operationId":"o","state":"failed","error":"not_delivered","lastSeq":2,"epoch":7,"replay":"unavailable"}""")!!
        assertNull(outcome.failure())
        val operation = parseCodexOperation(outcome)!!
        assertEquals(listOf("failed", "not_delivered", "2", "true"), listOf(operation.state, operation.error, operation.lastSeq.toString(), operation.replayUnavailable.toString()))
        assertEquals("thread_busy", parseCodexObject("""{"error":"thread_busy"}""")!!.failure())
        assertNull(parseCodexEvent("""{"event":"other","operationId":"o","seq":1,"kind":"state"}"""))
        assertNull(parseCodexEvent("""{"event":"codex.turn","operationId":"o","kind":"state"}"""))
    }

    @Test
    fun historyPiecesKeepTheirOrderAndMalformedOnesAreSkipped() {
        val page = parseCodexHistory(parseCodexObject("""{"entries":[
            {"id":"s","turn":"t2","kind":"status","text":"stopped","status":"interrupted"},
            {"id":"a","turn":"t2","kind":"assistant","text":"b","part":1,"parts":2},
            {"kind":"assistant","text":"no id"},
            {"id":"x","turn":"t2","kind":"future-kind","text":"skipped"},
            {"id":"a","turn":"t2","kind":"assistant","text":"a","part":0,"parts":2},
            {"id":"a","turn":"t1","kind":"assistant","text":"same id, earlier turn"}],"nextCursor":""}""")!!)!!
        assertNull(page.nextCursor)
        assertEquals(
            listOf("same id, earlier turn" to "t1", "ab" to "t2", "stopped" to "t2"),
            assembleCodexHistory(page.pieces).map { it.text to it.turn }
        )
        assertNull(parseCodexHistory(parseCodexObject("""{"threadId":"t"}""")!!))
    }
}
