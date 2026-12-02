package com.andychen.magpie.shared.codex

import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent

internal const val THREAD_A = "01a2170a-064d-7d82-8f33-92850da324de"
internal const val THREAD_B = "01a2170a-6f81-7961-824d-e03cb3c3db86"

/** A scripted Mac: the test answers each request and pushes each event. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CodexHarness(
    private val scope: TestScope,
    var stored: CodexPendingSend? = null,
    var now: Long = 1_800_000_000_000
) {
    class Call(val type: String, val fields: String, val result: Continuation<String?>)

    val calls = ArrayDeque<Call>()
    /** Every request written and every record saved, in the order they happened. */
    val journal = ArrayList<String>()
    var failSaves = false
    private var listener: CodexLinkListener? = null
    private var available = false
    private var nextId = 0

    val controller = CodexController(
        link = object : CodexLink {
            override suspend fun request(type: String, fields: String): String? {
                if (!available) return null
                journal += type
                return suspendCoroutine { calls.addLast(Call(type, fields, it)) }
            }

            override fun attach(listener: CodexLinkListener): CodexLinkAttachment {
                this@CodexHarness.listener = listener
                listener.onAvailable(available)
                return CodexLinkAttachment { this@CodexHarness.listener = null }
            }
        },
        store = object : CodexPendingStore {
            override suspend fun load(): CodexPendingSend? = stored

            override suspend fun save(pending: CodexPendingSend) {
                if (failSaves) error("disk full")
                stored = pending
                journal += "save:${pending.phase}"
            }

            override suspend fun clear() {
                stored = null
                journal += "clear"
            }
        },
        clock = { now },
        ids = { "operation-${(++nextId).toString().padStart(6, '0')}" },
        dispatcher = StandardTestDispatcher(scope.testScheduler)
    )

    val state: CodexState get() = controller.state
    val send: CodexSendState? get() = controller.state.send

    fun written(type: String): Int = journal.count { it == type }

    /** Opens or closes the authorized connection. Closing ends every waiting request without a reply. */
    fun link(up: Boolean) {
        available = up
        listener?.onAvailable(up)
        if (!up) while (calls.isNotEmpty()) calls.removeFirst().result.resume(null)
        scope.runCurrent()
    }

    fun event(operationId: String, epoch: String, seq: Int, rest: String) {
        listener?.onEvent(
            """{"v":1,"type":"event","event":"codex.turn","operationId":"$operationId","epoch":"$epoch","seq":$seq,$rest}"""
        )
        scope.runCurrent()
    }

    fun answer(type: String, body: String?): Call {
        val call = calls.firstOrNull { it.type == type } ?: error("No $type request is waiting: ${calls.map { it.type }}")
        calls.remove(call)
        call.result.resume(body)
        scope.runCurrent()
        return call
    }

    fun expectIdle() = assertEquals(emptyList(), calls.map { it.type })

    /** Connects to a Mac with Codex enabled and one listed session. */
    fun connect(sessions: String = """{"id":"$THREAD_A","title":"Session","cwd":"~/project","updatedAt":1,"busy":false}""") {
        controller.start()
        scope.runCurrent()
        link(true)
        answer("codex.status", READY)
        answer("codex.sessions.list", """{"sessions":[$sessions]}""")
    }

    fun open(threadId: String = THREAD_A, history: String = """{"threadId":"$threadId","entries":[]}""") {
        controller.openSession(threadId)
        scope.runCurrent()
        answer("codex.session.read", history)
    }

    fun type(text: String) {
        controller.updateDraft(text)
        controller.send()
        scope.runCurrent()
    }

    fun close() {
        controller.close()
        while (calls.isNotEmpty()) calls.removeFirst().result.resume(null)
        scope.runCurrent()
    }

    companion object {
        const val READY = """{"protocol":1,"enabled":true,"readOnly":true,"approvals":"declined","maxPromptBytes":4000}"""

        fun operation(id: String, state: String, epoch: String = "e1", lastSeq: Int = 0, extra: String = "") =
            """{"operationId":"$id","threadId":"$THREAD_A","state":"$state","lastSeq":$lastSeq,"epoch":"$epoch","replay":"complete"$extra}"""

        fun piece(id: String, kind: String, text: String, part: Int = 0, parts: Int = 1, extra: String = "") =
            """{"id":"$id","turn":"turn-$id","kind":"$kind","text":"$text","part":$part,"parts":$parts$extra}"""
    }
}
