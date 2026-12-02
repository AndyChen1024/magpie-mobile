package com.andychen.magpie_android.phone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

class PhoneRelaySessionTest {
    @Test
    fun repliesAreRoutedByIdWhileEventsArriveInOrder() = runBlocking {
        FakeMac().use { mac ->
            val held = CopyOnWriteArrayList<Pair<FakeMac.Connection, JsonObject>>()
            mac.onRequest = { connection, request -> held += connection to request }
            val identity = PhoneIdentity.generate()
            PhoneRelaySession(PhoneRelaySession.client(), mac.offer).use { session ->
                session.handshake()
                session.authorize(identity, ticket = null, label = "")
                val events = Channel<String>(Channel.UNLIMITED)
                val collector = launch(Dispatchers.Default) { session.events.collect { events.send(it) } }

                val list = async(Dispatchers.Default) { session.exchange("codex.sessions.list", JsonObject(emptyMap()), 5_000) }
                val read = async(Dispatchers.Default) {
                    session.exchange("codex.session.read", buildJsonObject { put("threadId", "thread-1") }, 5_000)
                }
                until { held.size == 2 }
                val connection = held[0].first
                val listRequest = held.first { it.second.string("type") == "codex.sessions.list" }.second
                val readRequest = held.first { it.second.string("type") == "codex.session.read" }.second

                // The Mac answers in the other order, with events in between.
                connection.event("operation-1", 1, buildJsonObject { put("kind", "state"); put("state", "running") })
                connection.reply(readRequest, buildJsonObject { put("threadId", "thread-1") })
                connection.event("operation-1", 2, buildJsonObject { put("kind", "delta"); put("text", "a") })
                connection.reply(listRequest, buildJsonObject { put("error", "codex_disabled") })
                connection.event("operation-1", 3, buildJsonObject { put("kind", "state"); put("state", "completed") })

                assertEquals("thread-1", read.await().string("threadId"))
                // A reply that reports an error is still that request's reply.
                assertEquals("codex_disabled", list.await().string("error"))
                assertEquals(listOf(1, 2, 3), List(3) { parseObject(withTimeout(5_000) { events.receive() }).number("seq") })

                // A replayed turn arrives as one burst of full frames.
                val text = "x".repeat(2_400)
                repeat(600) { connection.event("operation-1", it + 4, buildJsonObject { put("kind", "delta"); put("text", text) }) }
                assertEquals((4..603).toList(), List(600) { parseObject(withTimeout(10_000) { events.receive() }).number("seq") })

                // A request that cannot fit one frame is never written, and the channel stays usable.
                assertThrows(PhoneRequestTooLarge::class.java) {
                    runBlocking { session.exchange("codex.turn.send", buildJsonObject { put("text", "\"".repeat(4_000)) }, 5_000) }
                }
                assertEquals(0, mac.count("codex.turn.send"))
                val status = async(Dispatchers.Default) { session.exchange("codex.status", JsonObject(emptyMap()), 5_000) }
                until { mac.count("codex.status") == 1 }
                connection.reply(mac.received.last(), buildJsonObject { put("enabled", true) })
                assertTrue("enabled" in status.await())

                // A reply that never comes ends with the connection, not with a guess.
                val unanswered = async(Dispatchers.Default) {
                    runCatching { session.exchange("codex.turn.get", JsonObject(emptyMap()), 5_000) }.exceptionOrNull()
                }
                until { mac.count("codex.turn.get") == 1 }
                connection.close()
                assertTrue(unanswered.await() is IOException)
                assertTrue(runCatching { session.exchange("codex.status", JsonObject(emptyMap()), 5_000) }.exceptionOrNull() is IOException)
                collector.join()
            }
        }
    }

    @Test
    fun pairingStyleRequestsKeepTheirErrorsAndReceipts() = runBlocking {
        FakeMac().use { mac ->
            mac.onRequest = { connection, request ->
                if (mac.count("host.get") == 1) {
                    connection.reply(request, buildJsonObject {
                        put("hostId", FakeMac.SERVER_ID)
                        put("displayName", "Fixture Mac")
                        put("receipt", "848354b0-491e-4972-99d3-f1941032d072")
                    })
                } else {
                    connection.reply(request, buildJsonObject { put("error", "device_not_authorized") })
                }
            }
            PhoneRelaySession(PhoneRelaySession.client(), mac.offer).use { session ->
                session.handshake()
                session.authorize(PhoneIdentity.generate(), ticket = null, label = "")
                assertEquals("Fixture Mac", session.readHost().displayName)
                val refused = runCatching { session.readHost() }.exceptionOrNull()
                assertEquals("device_not_authorized", (refused as PhoneServerError).code)
            }
        }
    }
}

internal suspend fun until(timeoutMs: Long = 10_000, condition: () -> Boolean) {
    withTimeout(timeoutMs) { while (!condition()) delay(10) }
}
