package com.andychen.magpie_android.codex

import com.andychen.magpie.shared.codex.CodexLink
import com.andychen.magpie.shared.codex.CodexLinkAttachment
import com.andychen.magpie.shared.codex.CodexLinkListener
import com.andychen.magpie_android.phone.PhoneRelaySession
import com.andychen.magpie_android.phone.PhoneRequestTooLarge
import com.andychen.magpie_android.phone.parseObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

/**
 * Codex requests on the connection the phone pairing already authorized.
 * It follows that connection's reconnects and holds no identity of its own.
 * [sessions] only carries connections authorized for this link's owner.
 */
internal class PhoneCodexLink(
    private val sessions: StateFlow<PhoneRelaySession?>,
    private val scope: CoroutineScope,
    private val onUnauthorized: (PhoneRelaySession) -> Unit,
) : CodexLink {
    override suspend fun request(type: String, fields: String): String? {
        val session = sessions.value ?: return null
        val reply = try {
            session.exchange(type, parseObject(fields), timeoutFor(type))
        } catch (_: PhoneRequestTooLarge) {
            // Nothing was written, so this is a refusal and never an unknown delivery.
            return """{"error":"request_too_large"}"""
        } catch (_: TimeoutCancellationException) {
            return null
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return null
        }
        val failure = (reply["error"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (failure == "device_not_authorized") onUnauthorized(session)
        return reply.toString()
    }

    override fun attach(listener: CodexLinkListener): CodexLinkAttachment {
        val job = scope.launch {
            var linked = false
            sessions.collectLatest { session ->
                // A replaced connection has lost the Mac's event subscriptions.
                if (linked) listener.onAvailable(false)
                linked = session != null
                listener.onAvailable(linked)
                session?.events?.collect { listener.onEvent(it) }
            }
        }
        return CodexLinkAttachment { job.cancel() }
    }

    // The Mac may start Codex before it can answer a list or a history page.
    private fun timeoutFor(type: String): Long = when (type) {
        "codex.status" -> 10_000
        "codex.turn.send" -> 30_000
        else -> 60_000
    }
}
