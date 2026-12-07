package com.andychen.magpie.shared.codex

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

// Phone-facing protocol 1 of the Mac plugin. Every field a host sends is optional here.

internal class CodexPiece(
    val id: String,
    val turn: String,
    val kind: CodexEntryKind,
    val text: String,
    val part: Int,
    val operationId: String?,
    val activity: String?,
    val status: String?
)

internal class CodexSessionsPage(val sessions: List<CodexSession>, val nextCursor: String?)

internal class CodexHistoryPage(val pieces: List<CodexPiece>, val nextCursor: String?)

internal class CodexStatusReply(val enabled: Boolean, val maxPromptBytes: Int)

/** The Mac's record of one operation, as sent in a reply. `epoch` is opaque. */
internal class CodexOperationReply(
    val state: String,
    val lastSeq: Long,
    val epoch: JsonPrimitive?,
    val replayUnavailable: Boolean,
    val error: String?
)

internal class CodexEvent(
    val operationId: String,
    val epoch: JsonPrimitive?,
    val seq: Long,
    val kind: String,
    val state: String?,
    val error: String?,
    val itemId: String?,
    val notice: String?,
    val text: String
)

internal fun parseCodexObject(body: String?): JsonObject? = try {
    body?.let { Json.parseToJsonElement(it) as? JsonObject }
} catch (_: Exception) {
    null
}

internal fun JsonObject.text(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.long(name: String): Long? =
    (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

internal fun JsonObject.flag(name: String): Boolean? =
    (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

private fun JsonObject.scalar(name: String): JsonPrimitive? =
    (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }

private fun JsonObject.objects(name: String): List<JsonObject> =
    (this[name] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

/**
 * The host's failure code, if this reply is a refusal. A reply that carries an
 * operation `state` describes that operation, and its `error` is the outcome.
 */
internal fun JsonObject.failure(): String? = if (text("state") != null) null else text("error")

internal fun parseCodexStatus(reply: JsonObject): CodexStatusReply? {
    val enabled = reply.flag("enabled") ?: return null
    val limit = reply.long("maxPromptBytes")?.takeIf { it in 1..DEFAULT_MAX_PROMPT_BYTES }?.toInt()
    return CodexStatusReply(enabled, limit ?: DEFAULT_MAX_PROMPT_BYTES)
}

internal fun parseCodexSessions(reply: JsonObject): CodexSessionsPage? {
    if (reply["sessions"] !is JsonArray) return null
    val sessions = reply.objects("sessions").mapNotNull { session ->
        val id = session.text("id")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        CodexSession(
            id = id,
            title = session.text("title").orEmpty(),
            cwd = session.text("cwd").orEmpty(),
            updatedAt = session.long("updatedAt") ?: 0,
            busy = session.flag("busy") ?: false
        )
    }
    return CodexSessionsPage(sessions, reply.text("nextCursor")?.takeIf { it.isNotEmpty() })
}

internal fun parseCodexHistory(reply: JsonObject): CodexHistoryPage? {
    if (reply["entries"] !is JsonArray) return null
    val pieces = reply.objects("entries").mapNotNull { piece ->
        val kind = when (piece.text("kind")) {
            "user" -> CodexEntryKind.USER
            "assistant" -> CodexEntryKind.ASSISTANT
            "activity" -> CodexEntryKind.ACTIVITY
            "status" -> CodexEntryKind.STATUS
            else -> return@mapNotNull null
        }
        CodexPiece(
            id = piece.text("id") ?: return@mapNotNull null,
            turn = piece.text("turn").orEmpty(),
            kind = kind,
            text = piece.text("text").orEmpty(),
            part = piece.long("part")?.toInt() ?: 0,
            operationId = piece.text("op"),
            activity = piece.text("activity"),
            status = piece.text("status")
        )
    }
    return CodexHistoryPage(pieces, reply.text("nextCursor")?.takeIf { it.isNotEmpty() })
}

/**
 * Pages arrive newest piece first, and a long message arrives tail first.
 * Reading the pieces backwards puts each message back in order.
 */
internal fun assembleCodexHistory(pieces: List<CodexPiece>): List<CodexEntry> {
    val entries = ArrayList<CodexEntry>()
    var first: CodexPiece? = null
    val text = StringBuilder()
    fun close() {
        val start = first ?: return
        entries += CodexEntry(
            id = start.id, turn = start.turn, kind = start.kind, text = text.toString(),
            operationId = start.operationId, activity = start.activity, status = start.status,
            partial = start.part > 0
        )
        text.clear()
    }
    for (index in pieces.indices.reversed()) {
        val piece = pieces[index]
        val current = first
        if (current == null || current.id != piece.id || current.turn != piece.turn) {
            close()
            first = piece
        }
        text.append(piece.text)
    }
    close()
    return entries
}

internal fun parseCodexOperation(reply: JsonObject): CodexOperationReply? {
    val state = reply.text("state") ?: return null
    return CodexOperationReply(
        state = state,
        lastSeq = reply.long("lastSeq") ?: 0,
        epoch = reply.scalar("epoch"),
        replayUnavailable = reply.text("replay") == "unavailable",
        error = reply.text("error")
    )
}

internal fun parseCodexEvent(body: String): CodexEvent? {
    val event = parseCodexObject(body) ?: return null
    if (event.text("event") != "codex.turn") return null
    return CodexEvent(
        operationId = event.text("operationId") ?: return null,
        epoch = event.scalar("epoch"),
        seq = event.long("seq") ?: return null,
        kind = event.text("kind") ?: return null,
        state = event.text("state"),
        error = event.text("error"),
        itemId = event.text("itemId"),
        notice = event.text("notice"),
        text = event.text("text").orEmpty()
    )
}

internal fun codexCursorFields(cursor: String?, threadId: String? = null): String = buildJsonObject {
    if (threadId != null) put("threadId", threadId)
    if (cursor != null) put("cursor", cursor)
}.toString()

internal fun codexSendFields(pending: CodexPendingSend): String = buildJsonObject {
    put("operationId", pending.operationId)
    put("threadId", pending.threadId)
    put("text", pending.text)
}.toString()

internal fun codexGetFields(operationId: String, afterSeq: Long, epoch: JsonElement?): String = buildJsonObject {
    put("operationId", operationId)
    put("afterSeq", afterSeq)
    if (epoch != null) put("epoch", epoch)
}.toString()

/** The stored form of a pending follow-up, shared by both platforms. */
fun CodexPendingSend.encode(): String = buildJsonObject {
    put("v", 1)
    put("operationId", operationId)
    put("threadId", threadId)
    put("text", text)
    put("createdAtMs", createdAtMs)
    put("phase", phase.name)
    // Earlier readers of version 1 ignore the added field.
    put("delivered", delivered)
}.toString()

/** Returns null for a record this version cannot read. */
fun decodeCodexPendingSend(stored: String): CodexPendingSend? {
    val record = parseCodexObject(stored) ?: return null
    if (record.long("v") != 1L) return null
    val phase = CodexSendPhase.entries.firstOrNull { it.name == record.text("phase") } ?: return null
    // Records written before delivery was stored have no flag. A malformed one is not guessed at.
    val delivered = if ("delivered" in record) record.flag("delivered") ?: return null else false
    return CodexPendingSend(
        operationId = record.text("operationId") ?: return null,
        threadId = record.text("threadId") ?: return null,
        text = record.text("text") ?: return null,
        createdAtMs = record.long("createdAtMs") ?: return null,
        phase = phase,
        delivered = delivered
    )
}
