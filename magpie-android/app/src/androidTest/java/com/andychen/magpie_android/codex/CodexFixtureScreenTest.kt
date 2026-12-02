package com.andychen.magpie_android.codex

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andychen.magpie.shared.codex.CodexController
import com.andychen.magpie_android.R
import com.andychen.magpie_android.ui.MagpieApp
import com.andychen.magpie_android.ui.ThemeMode
import com.andychen.magpie_android.ui.theme.MagpieTheme
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Sessions tab on the scripted fixture. No Mac, relay or pairing is involved. */
@RunWith(AndroidJUnit4::class)
class CodexFixtureScreenTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var controller: CodexController? = null

    @After
    fun tearDown() {
        controller?.close()
        scope.cancel()
    }

    @Test
    fun browsesHistoryStreamsAFollowUpAndSettlesALostReply() {
        val fixture = show(CodexFixtureLink(scope, stepMs = 60))
        val first = "Fixture · Plan the Android UI"

        waitForText(first)
        compose.onNodeWithTag("codex_fixture").assertIsDisplayed()
        compose.onNodeWithTag("codex_sessions").performScrollToNode(hasTestTag("codex_sessions_more"))
        compose.onNodeWithTag("codex_sessions_more").performClick()
        waitForText("Fixture · Empty session")

        compose.onNodeWithTag("codex_sessions").performScrollToNode(hasText(first))
        compose.onNodeWithText(first).performClick()
        waitForText("Fixture: usage first, then sessions.")
        compose.onNodeWithTag("codex_read_only").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.codex_read_only)).assertIsDisplayed()

        // The newest page ends inside a long message. The earlier page completes it.
        compose.onNodeWithTag("codex_history").performScrollToNode(hasTestTag("codex_load_earlier"))
        compose.onNodeWithTag("codex_load_earlier").performClick()
        compose.waitUntil(10_000) { fixture.requests.count { it == "codex.session.read" } == 2 }
        compose.onNodeWithTag("codex_history").performScrollToNode(hasText(CodexFixtureLink.LONG_REPLY))
        compose.onNodeWithText(CodexFixtureLink.LONG_REPLY).assertIsDisplayed()

        compose.onNodeWithTag("codex_input").performTextInput("hello from the test")
        compose.onNodeWithTag("codex_send").performClick()
        waitForText("Fixture reply to: hello from the test")
        waitUntilGone("codex_send_block")
        assertEquals(1, fixture.turnsStarted.values.sum())

        // The reply and the first check are lost. Nothing is sent again, and one tap settles it.
        compose.onNodeWithTag("codex_input").performTextInput("second [lost]")
        compose.onNodeWithTag("codex_send").performClick()
        waitForTag("codex_check")
        compose.onNodeWithText(label(R.string.codex_phase_unknown)).assertIsDisplayed()
        compose.onNodeWithTag("codex_send").assertIsNotEnabled()
        assertEquals(2, fixture.requests.count { it == "codex.turn.send" })
        compose.onNodeWithTag("codex_check").performClick()
        waitForText("Fixture reply to: second [lost]")
        waitUntilGone("codex_send_block")
        assertEquals(2, fixture.requests.count { it == "codex.turn.send" })
        assertEquals(listOf(1, 1), fixture.turnsStarted.values.toList())

        compose.onNodeWithTag("codex_back").performClick()
        waitForText(first)
    }

    @Test
    fun aMacWithCodexTurnedOffSaysWhereToEnableIt() {
        show(CodexFixtureLink(scope, enabled = false, stepMs = 60))
        waitForText(label(R.string.codex_disabled))
        compose.onNodeWithTag("codex_availability").assertIsDisplayed()
        compose.onAllNodesWithText("Fixture · Plan the Android UI").fetchSemanticsNodes().let { assertEquals(0, it.size) }
    }

    private fun show(fixture: CodexFixtureLink): CodexFixtureLink {
        val controller = CodexController(fixture, CodexFixtureStore(), { System.currentTimeMillis() }) { UUID.randomUUID().toString() }
        this.controller = controller
        val actions = controller.actions()
        compose.setContent {
            var state by remember { mutableStateOf(controller.state) }
            DisposableEffect(controller) {
                val binding = controller.observe { state = it }
                controller.start()
                onDispose { binding.cancel() }
            }
            MagpieTheme(ThemeMode.Light) {
                MagpieApp(
                    ThemeMode.Light, onThemeChange = {},
                    sessionsContent = { openPhone -> CodexSessionsPage(state, actions, fixture = true, onOpenPhone = openPhone) },
                    sessionsShowDemo = false, startOnSessions = true
                ) {}
            }
        }
        return fixture
    }

    private fun label(id: Int): String = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun waitForText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForTag(tag: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitUntilGone(tag: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
    }
}
