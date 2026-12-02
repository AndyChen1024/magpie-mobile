package com.andychen.magpie_android.codex

import com.andychen.magpie.shared.codex.CodexAvailability
import com.andychen.magpie.shared.codex.CodexController
import com.andychen.magpie.shared.codex.CodexPhase
import com.andychen.magpie.shared.codex.CodexSendPhase
import com.andychen.magpie_android.phone.until
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Executors

/** The scripted Mac behind the debug fixture, driven through the real controller. */
@OptIn(ExperimentalCoroutinesApi::class)
class CodexFixtureTest {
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
    fun listsPagesHistoryStreamsAFollowUpAndSettlesLostAndUndeliveredOnes() = runBlocking {
        val fixture = CodexFixtureLink(scope, stepMs = 15)
        var nextId = 0
        val controller = CodexController(fixture, CodexFixtureStore(), { 0L }) { "fixture-operation-${++nextId}" }
        try {
            controller.start()
            until { controller.state.sessions.phase == CodexPhase.READY }
            assertEquals(2, controller.state.sessions.sessions.size)
            controller.loadMoreSessions()
            until { controller.state.sessions.sessions.size == 3 }
            assertTrue(controller.state.sessions.sessions.all { it.title.startsWith("Fixture · ") })

            val thread = controller.state.sessions.sessions.first().id
            controller.openSession(thread)
            until { controller.state.history.phase == CodexPhase.READY }
            assertTrue(controller.state.history.entries.first().partial)
            controller.loadEarlier()
            until { controller.state.history.entries.size == 5 }
            assertEquals(CodexFixtureLink.LONG_REPLY, controller.state.history.entries[2].text)
            controller.loadEarlier()
            until { controller.state.history.nextCursor == null }
            assertEquals(8 - 1, controller.state.history.entries.size)

            controller.updateDraft("hello")
            controller.send()
            until { controller.state.send?.phase == CodexSendPhase.RUNNING && controller.state.send?.streamed?.isNotEmpty() == true }
            until { controller.state.send == null }
            assertEquals(
                listOf("hello", "Fixture reply to: hello"), controller.state.history.entries.takeLast(2).map { it.text }
            )

            // The reply and the first check are lost. Only an explicit check settles it.
            controller.updateDraft("second [lost]")
            controller.send()
            until { controller.state.send?.checkFailed == true }
            assertEquals(CodexSendPhase.DELIVERY_UNKNOWN, controller.state.send?.phase)
            controller.checkDelivery()
            until { controller.state.send == null }
            assertEquals("Fixture reply to: second [lost]", controller.state.history.entries.last().text)

            // The Mac never saw this one. It runs once, after an explicit resend under the same id.
            controller.updateDraft("third [never]")
            controller.send()
            until { controller.state.send?.phase == CodexSendPhase.NOT_DELIVERED }
            assertNull(fixture.turnsStarted["fixture-operation-3"])
            controller.resend()
            until { controller.state.send == null }

            controller.updateDraft("fourth [busy]")
            controller.send()
            until { controller.state.sendFailure == "thread_busy" }
            assertEquals("fourth [busy]", controller.state.draft)

            assertEquals(mapOf("fixture-operation-1" to 1, "fixture-operation-2" to 1, "fixture-operation-3" to 1), fixture.turnsStarted.toMap())
            assertEquals(5, fixture.requests.count { it == "codex.turn.send" })
        } finally {
            controller.close()
        }
    }

    @Test
    fun aMacWithCodexTurnedOffListsNothing() = runBlocking {
        val controller = CodexController(CodexFixtureLink(scope, enabled = false, stepMs = 15), CodexFixtureStore(), { 0L }) { "unused" }
        try {
            controller.start()
            until { controller.state.availability == CodexAvailability.DISABLED }
            assertTrue(controller.state.sessions.sessions.isEmpty())
        } finally {
            controller.close()
        }
    }
}
