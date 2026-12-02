package com.andychen.magpie_android.codex

import android.content.Intent
import com.andychen.magpie.shared.codex.CodexLink
import com.andychen.magpie.shared.codex.CodexLinkAttachment
import com.andychen.magpie.shared.codex.CodexLinkListener
import com.andychen.magpie.shared.codex.CodexPendingSend
import com.andychen.magpie.shared.codex.CodexPendingStore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Debug builds only. `adb shell am start -n <applicationId>/com.andychen.magpie_android.MainActivity
 * --ez codex_fixture true` opens the Sessions tab on scripted data. Add
 * `--es codex_fixture_scenario disabled` for a Mac with Codex access turned off.
 */
internal fun codexFixtureBackend(intent: Intent?): CodexBackend? {
    if (intent?.getBooleanExtra("codex_fixture", false) != true) return null
    val disabled = intent.getStringExtra("codex_fixture_scenario") == "disabled"
    return CodexBackend({ scope -> CodexFixtureLink(scope, enabled = !disabled) }, CodexFixtureStore())
}

/** The fixture never writes the real follow-up record. */
internal class CodexFixtureStore : CodexPendingStore {
    @Volatile private var pending: CodexPendingSend? = null
    override suspend fun load(): CodexPendingSend? = pending
    override suspend fun save(pending: CodexPendingSend) {
        this.pending = pending
    }

    override suspend fun clear() {
        pending = null
    }
}

/**
 * A scripted Mac that follows phone protocol 1 in memory. Markers in a message
 * choose the outcome: `[lost]` runs the turn but loses the reply and the first
 * check, `[never]` drops the first copy before the Mac sees it, `[busy]` is refused.
 */
internal class CodexFixtureLink(
    private val scope: CoroutineScope,
    private val enabled: Boolean = true,
    private val stepMs: Long = 150,
) : CodexLink {
    private class Entry(val id: String, val kind: String, val text: String, val operationId: String? = null)
    private class Thread(val id: String, val title: String, val cwd: String, val updatedAt: Long, val turns: MutableList<List<Entry>>)
    private class Operation(val id: String, val threadId: String, val text: String) {
        var state = "accepted"
        var subscribed = true
        var failedChecks = 0
        val events = ArrayList<JsonObject>()
    }

    private val mutex = Mutex()
    private val operations = HashMap<String, Operation>()
    private val dropped = HashSet<String>()
    @Volatile private var listener: CodexLinkListener? = null

    /** Every request type the phone wrote, in order. */
    val requests = CopyOnWriteArrayList<String>()

    /** How many turns the scripted Mac started, by operation id. */
    val turnsStarted = ConcurrentHashMap<String, Int>()

    private val threads = listOf(
        Thread(
            "01a2170a-064d-7d82-8f33-000000000001", "Fixture · Plan the Android UI", "~/fixture/magpie-mobile", 1_795_680_000,
            mutableListOf(
                listOf(Entry("u1", "user", "Fixture: outline the navigation."), Entry("a1", "assistant", "Fixture: five tabs, with usage under More.")),
                listOf(
                    Entry("u2", "user", "Fixture: which screens need a host?"),
                    Entry("c2", "activity", "/bin/zsh -lc 'ls docs'"),
                    Entry("a2", "assistant", LONG_REPLY),
                ),
                listOf(Entry("u3", "user", "Fixture: summarize the plan."), Entry("a3", "assistant", "Fixture: usage first, then sessions.")),
            )
        ),
        Thread(
            "01a2170a-064d-7d82-8f33-000000000002", "Fixture · Update the README", "~/fixture/docs", 1_795_670_000,
            mutableListOf(listOf(Entry("u1", "user", "Fixture: check the build steps."), Entry("a1", "assistant", "Fixture: the steps match the project.")))
        ),
        Thread("01a2170a-064d-7d82-8f33-000000000003", "Fixture · Empty session", "~/fixture/empty", 1_795_660_000, mutableListOf()),
    )

    override fun attach(listener: CodexLinkListener): CodexLinkAttachment {
        this.listener = listener
        listener.onAvailable(true)
        return CodexLinkAttachment { this.listener = null }
    }

    override suspend fun request(type: String, fields: String): String? {
        delay(stepMs / 3)
        val request = Json.parseToJsonElement(fields) as JsonObject
        return mutex.withLock {
            requests += type
            when (type) {
                "codex.status" -> buildJsonObject {
                    put("protocol", 1)
                    put("enabled", enabled)
                    put("readOnly", true)
                    put("approvals", "declined")
                    put("maxPromptBytes", 4000)
                }
                else -> if (!enabled) refusal("codex_disabled") else when (type) {
                    "codex.sessions.list" -> sessions(request.text("cursor"))
                    "codex.session.read" -> history(request.text("threadId"), request.text("cursor"))
                    "codex.turn.send" -> send(request)
                    "codex.turn.get" -> get(request)
                    else -> refusal("unsupported_request")
                }
            }?.toString()
        }
    }

    private fun sessions(cursor: String?): JsonObject {
        val page = if (cursor == null) threads.take(2) else threads.drop(2)
        return buildJsonObject {
            put("sessions", buildJsonArray {
                for (thread in page) add(buildJsonObject {
                    put("id", thread.id)
                    put("title", thread.title)
                    put("cwd", thread.cwd)
                    put("updatedAt", thread.updatedAt)
                    put("busy", operations.values.any { it.threadId == thread.id && it.state in setOf("accepted", "running") })
                })
            })
            if (cursor == null) put("nextCursor", "page-2")
        }
    }

    /** Newest piece first, three pieces to a page, long messages in two parts. */
    private fun history(threadId: String?, cursor: String?): JsonObject {
        val thread = threads.firstOrNull { it.id == threadId } ?: return refusal("thread_not_found")
        val pieces = ArrayList<JsonObject>()
        thread.turns.forEachIndexed { turn, entries ->
            for (entry in entries) {
                val parts = if (entry.text.length > PART_CHARS) entry.text.chunked(PART_CHARS) else listOf(entry.text)
                parts.forEachIndexed { part, text ->
                    pieces += buildJsonObject {
                        put("id", entry.id)
                        put("turn", "turn-${turn + 1}")
                        put("kind", entry.kind)
                        put("text", text)
                        put("part", part)
                        put("parts", parts.size)
                        if (entry.operationId != null) put("op", entry.operationId)
                        if (entry.kind == "activity") put("activity", "command")
                    }
                }
            }
        }
        pieces.reverse()
        val start = cursor?.toIntOrNull() ?: 0
        val end = minOf(start + PAGE_PIECES, pieces.size)
        return buildJsonObject {
            put("threadId", thread.id)
            put("entries", JsonArray(pieces.subList(minOf(start, end), end)))
            if (end < pieces.size) put("nextCursor", end.toString())
        }
    }

    private fun send(request: JsonObject): JsonObject? {
        val id = request.text("operationId") ?: return refusal("invalid_request")
        val text = request.text("text") ?: return refusal("invalid_request")
        val thread = threads.firstOrNull { it.id == request.text("threadId") } ?: return refusal("thread_not_found")
        operations[id]?.let { known ->
            known.subscribed = true
            replay(known, 0)
            return describe(known, duplicate = true)
        }
        if ("[busy]" in text) return refusal("thread_busy")
        // The first copy never reaches the Mac. A later copy under the same id does.
        if ("[never]" in text && dropped.add(id)) return null
        val operation = Operation(id, thread.id, text)
        operations[id] = operation
        turnsStarted[id] = (turnsStarted[id] ?: 0) + 1
        val lost = "[lost]" in text
        if (lost) {
            operation.subscribed = false
            operation.failedChecks = 1
        }
        scope.launch { run(operation, thread) }
        return if (lost) null else describe(operation, duplicate = false)
    }

    private fun get(request: JsonObject): JsonObject? {
        val operation = operations[request.text("operationId")] ?: return refusal("unknown_operation")
        if (operation.failedChecks > 0) {
            operation.failedChecks--
            return null
        }
        operation.subscribed = true
        replay(operation, (request["afterSeq"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0)
        return describe(operation, duplicate = null)
    }

    private suspend fun run(operation: Operation, thread: Thread) {
        val reply = "Fixture reply to: ${operation.text}"
        delay(stepMs)
        emit(operation) { put("kind", "state"); put("state", "running"); put("turnId", "fixture-turn") }
        for (chunk in reply.chunked((reply.length + 2) / 3)) {
            delay(stepMs)
            emit(operation) { put("kind", "delta"); put("itemId", "fixture-reply"); put("text", chunk) }
        }
        delay(stepMs)
        mutex.withLock {
            thread.turns += listOf(
                Entry("u-${operation.id}", "user", operation.text, operation.id), Entry("a-${operation.id}", "assistant", reply)
            )
        }
        emit(operation) { put("kind", "state"); put("state", "completed") }
    }

    private suspend fun emit(operation: Operation, fill: JsonObjectBuilder.() -> Unit) = mutex.withLock {
        val event = buildJsonObject {
            put("v", 1)
            put("type", "event")
            put("event", "codex.turn")
            put("operationId", operation.id)
            put("epoch", EPOCH)
            put("seq", operation.events.size + 1)
            fill()
        }
        (event["state"] as? JsonPrimitive)?.let { operation.state = it.content }
        operation.events += event
        if (operation.subscribed) listener?.onEvent(event.toString())
    }

    private fun replay(operation: Operation, afterSeq: Int) {
        for (event in operation.events.drop(afterSeq)) listener?.onEvent(event.toString())
    }

    private fun describe(operation: Operation, duplicate: Boolean?) = buildJsonObject {
        put("operationId", operation.id)
        put("threadId", operation.threadId)
        put("state", operation.state)
        put("lastSeq", operation.events.size)
        put("epoch", EPOCH)
        put("replay", "complete")
        if (duplicate != null) put("duplicate", duplicate)
    }

    private fun refusal(code: String) = buildJsonObject { put("error", code) }

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

    companion object {
        private const val EPOCH = "fixture"
        private const val PAGE_PIECES = 3
        private const val PART_CHARS = 120
        const val LONG_REPLY = "Fixture: the long reply starts here. Usage reads the LAN gateway, sessions read Codex on the paired Mac, " +
            "and every other tab stays on demo data until its host interface exists. The long reply ends here."
    }
}
