package com.andychen.magpie_android.codex

import com.andychen.magpie.shared.codex.CodexAvailability
import com.andychen.magpie.shared.codex.CodexController
import com.andychen.magpie.shared.codex.CodexPendingSend
import com.andychen.magpie.shared.codex.CodexPendingStore
import com.andychen.magpie.shared.codex.CodexPhase
import com.andychen.magpie.shared.codex.CodexSendPhase
import com.andychen.magpie_android.phone.FakeMac
import com.andychen.magpie_android.phone.PhoneIdentity
import com.andychen.magpie_android.phone.PhoneRelaySession
import com.andychen.magpie_android.phone.string
import com.andychen.magpie_android.phone.until
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneCodexLinkTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
        main.close()
    }

    @Test
    fun aSendTheMacReceivedIsCheckedAfterReconnectingAndNeverWrittenAgain() = runBlocking {
        FakeMac().use { mac ->
            var delivered: String? = null
            val unauthorized = AtomicInteger()
            mac.onRequest = { connection, request ->
                when (request.string("type")) {
                    "codex.status" -> connection.reply(request, buildJsonObject { put("protocol", 1); put("enabled", true) })
                    "codex.sessions.list" -> connection.reply(request, buildJsonObject {
                        put("sessions", buildJsonArray { add(buildJsonObject { put("id", THREAD); put("title", "Session") }) })
                    })
                    "codex.session.read" -> connection.reply(request, buildJsonObject {
                        put("threadId", THREAD)
                        put("entries", delivered?.let { operationId ->
                            buildJsonArray {
                                add(buildJsonObject { put("id", "a1"); put("turn", "t1"); put("kind", "assistant"); put("text", "It arrived.") })
                                add(buildJsonObject {
                                    put("id", "u1"); put("turn", "t1"); put("kind", "user"); put("text", "did this arrive?"); put("op", operationId)
                                })
                            }
                        } ?: JsonArray(emptyList()))
                    })
                    // The Mac takes the follow-up, then the connection dies before any reply.
                    "codex.turn.send" -> {
                        delivered = request.string("operationId")
                        connection.abort()
                    }
                    "codex.turn.get" -> {
                        val operationId = request.string("operationId")
                        connection.event(operationId, 1, buildJsonObject { put("kind", "state"); put("state", "running") })
                        connection.event(operationId, 2, buildJsonObject { put("kind", "delta"); put("itemId", "a1"); put("text", "It arrived.") })
                        connection.event(operationId, 3, buildJsonObject { put("kind", "state"); put("state", "completed") })
                        connection.reply(request, buildJsonObject {
                            put("operationId", operationId); put("threadId", THREAD); put("state", "completed")
                            put("lastSeq", 3); put("epoch", "e1"); put("replay", "complete")
                        })
                    }
                }
            }
            val sessions = MutableStateFlow<PhoneRelaySession?>(null)
            val store = MemoryStore()
            val controller = CodexController(
                PhoneCodexLink(sessions, scope) { unauthorized.incrementAndGet() }, store,
                { System.currentTimeMillis() }, { "operation-0000000001" }
            )
            val identity = PhoneIdentity.generate()
            val client = PhoneRelaySession.client()
            suspend fun connect() = PhoneRelaySession(client, mac.offer).also {
                it.handshake()
                it.authorize(identity, ticket = null, label = "")
            }
            try {
                controller.start()
                val first = connect()
                sessions.value = first
                until { controller.state.availability == CodexAvailability.READY && controller.state.sessions.phase == CodexPhase.READY }
                controller.openSession(THREAD)
                until { controller.state.history.phase == CodexPhase.EMPTY }
                controller.updateDraft("did this arrive?")
                controller.send()

                until { controller.state.send?.phase == CodexSendPhase.DELIVERY_UNKNOWN && controller.state.send?.checkFailed == true }
                assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, store.pending?.phase)
                assertEquals("operation-0000000001", store.pending?.operationId)
                assertEquals(1, mac.count("codex.turn.send"))
                assertEquals(0, mac.count("codex.turn.get"))

                // The pairing layer drops the dead connection and authorizes a new one.
                sessions.value = null
                first.close()
                delay(300)
                assertEquals(1, mac.count("codex.turn.send"))
                sessions.value = connect()

                until { controller.state.send == null }
                assertNull(store.pending)
                assertEquals(listOf("did this arrive?", "It arrived."), controller.state.history.entries.map { it.text })
                assertEquals("operation-0000000001", controller.state.history.entries.first().operationId)
                assertEquals(1, mac.count("codex.turn.send"))
                assertTrue(mac.count("codex.turn.get") >= 1)
                assertEquals(0, unauthorized.get())
            } finally {
                controller.close()
                sessions.value?.close()
            }
        }
    }

    @Test
    fun anOversizedFollowUpIsRefusedLocallyAndARevokedReplyIsReported() = runBlocking {
        FakeMac().use { mac ->
            val unauthorized = AtomicInteger()
            mac.onRequest = { connection, request -> connection.reply(request, buildJsonObject { put("error", "device_not_authorized") }) }
            val sessions = MutableStateFlow<PhoneRelaySession?>(null)
            val link = PhoneCodexLink(sessions, scope) { unauthorized.incrementAndGet() }
            assertNull(link.request("codex.status", "{}"))

            PhoneRelaySession(PhoneRelaySession.client(), mac.offer).use { session ->
                session.handshake()
                session.authorize(PhoneIdentity.generate(), ticket = null, label = "")
                sessions.value = session
                val oversized = buildJsonObject { put("operationId", "operation-0000000001"); put("text", "\n".repeat(4_000)) }
                assertEquals("""{"error":"request_too_large"}""", link.request("codex.turn.send", oversized.toString()))
                assertEquals(0, mac.count("codex.turn.send"))
                assertEquals(0, unauthorized.get())

                assertTrue(checkNotNull(link.request("codex.sessions.list", "{}")).contains("device_not_authorized"))
                assertEquals(1, unauthorized.get())
            }
        }
    }

    private class MemoryStore : CodexPendingStore {
        @Volatile var pending: CodexPendingSend? = null
        override suspend fun load(): CodexPendingSend? = pending
        override suspend fun save(pending: CodexPendingSend) {
            this.pending = pending
        }

        override suspend fun clear() {
            pending = null
        }
    }

    private companion object {
        const val THREAD = "01a2170a-064d-7d82-8f33-92850da324de"
    }
}
