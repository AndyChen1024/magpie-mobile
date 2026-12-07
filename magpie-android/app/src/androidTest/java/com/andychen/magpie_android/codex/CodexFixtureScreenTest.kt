package com.andychen.magpie_android.codex

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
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
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.dp
import java.io.File
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andychen.magpie.shared.codex.CodexController
import com.andychen.magpie_android.R
import com.andychen.magpie_android.ui.Destination
import com.andychen.magpie_android.ui.HostChip
import com.andychen.magpie_android.ui.HostStatus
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Sessions tab on the scripted fixture. No Mac, relay or pairing is involved. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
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
        // The read-only terms take one line until asked for, then collapse again.
        compose.onNodeWithText(label(R.string.codex_read_only_short)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.codex_read_only)).assertDoesNotExist()
        compose.onNodeWithTag("codex_read_only").performClick()
        compose.onNodeWithText(label(R.string.codex_read_only)).assertIsDisplayed()
        compose.onNodeWithTag("codex_read_only").performClick()
        compose.onNodeWithText(label(R.string.codex_read_only)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.codex_fixture_banner)).assertDoesNotExist()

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
    fun anotherSessionKeepsItsDraftButCannotSendWhileTheOpenFollowUpIsUnsettled() {
        val fixture = show(CodexFixtureLink(scope, stepMs = 60))
        val first = "Fixture · Plan the Android UI"
        val second = "Fixture · Update the README"
        waitForText(first)
        compose.onNodeWithText(first).performClick()
        waitForText("Fixture: usage first, then sessions.")
        // The session detail replaces the root bars with its own header and host button.
        compose.onNodeWithTag("nav_sessions").assertDoesNotExist()
        compose.onNodeWithTag("host_button").assertIsDisplayed()
        compose.onNodeWithTag("codex_input").performTextInput("check [lost]")
        compose.onNodeWithTag("codex_send").performClick()
        waitForTag("codex_check")
        assertEquals(1, fixture.requests.count { it == "codex.turn.send" })

        compose.onNodeWithTag("codex_back").performClick()
        waitForTag("codex_pending")
        compose.onNodeWithTag("codex_sessions").performScrollToNode(hasText(second))
        compose.onNodeWithText(second).performClick()
        waitForText("Fixture: the steps match the project.")
        compose.onNodeWithTag("codex_input").performTextInput("a draft for the README")
        compose.onNodeWithTag("codex_send").assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.codex_input_other_thread)).assertIsDisplayed()

        // The way back stays reachable while this session has its own draft.
        // The test host pans its window for the keyboard instead of resizing like MainActivity.
        Espresso.closeSoftKeyboard()
        compose.onNodeWithTag("codex_return_original").assertIsDisplayed().performClick()
        waitForTag("codex_check")
        compose.onNodeWithTag("codex_return_original").assertDoesNotExist()
        assertEquals(1, fixture.requests.count { it == "codex.turn.send" })

        compose.onNodeWithTag("codex_back").performClick()
        waitForText(second)
        compose.onNodeWithTag("codex_sessions").performScrollToNode(hasText(second))
        compose.onNodeWithText(second).performClick()
        waitForText("Fixture: the steps match the project.")
        compose.onNodeWithTag("codex_input").assert(hasText("a draft for the README"))

        compose.onNodeWithTag("codex_return_original").performClick()
        waitForTag("codex_check")
        compose.onNodeWithTag("codex_check").performClick()
        waitForText("Fixture reply to: check [lost]")
        waitUntilGone("codex_send_block")
        assertEquals(1, fixture.requests.count { it == "codex.turn.send" })
        assertEquals(listOf(1), fixture.turnsStarted.values.toList())
    }

    @Test
    fun aMacWithCodexTurnedOffSaysWhereToEnableIt() {
        show(CodexFixtureLink(scope, enabled = false, stepMs = 60))
        waitForText(label(R.string.codex_disabled))
        compose.onNodeWithTag("codex_availability").assertIsDisplayed()
        compose.onAllNodesWithText("Fixture · Plan the Android UI").fetchSemanticsNodes().let { assertEquals(0, it.size) }
    }

    @Test
    fun aNarrowWindowWithLargeTextStillShowsTheThreadAndTheInput() {
        show(CodexFixtureLink(scope, stepMs = 60), DpSize(320.dp, 640.dp), fontScale = 1.6f)
        val first = "Fixture · Plan the Android UI"
        waitForText(first)
        compose.onNodeWithText(first).performClick()
        waitForText("Fixture: usage first, then sessions.")
        compose.onNodeWithText(label(R.string.codex_read_only)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.codex_fixture_banner)).assertDoesNotExist()
        compose.onNodeWithTag("codex_input").assertIsDisplayed()
        compose.onNodeWithTag("codex_send").assertIsDisplayed()
        val history = compose.onNodeWithTag("codex_history").getBoundsInRoot()
        // At least a few lines of 1.6x body text remain for the conversation itself.
        assertTrue("history is ${history.height}", history.height >= 200.dp)
        saveScreenshot("android-thread-large.png")
    }

    private fun saveScreenshot(name: String) {
        val directory = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        File(directory, name).outputStream().use { stream ->
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }

    private fun show(fixture: CodexFixtureLink, size: DpSize? = null, fontScale: Float? = null): CodexFixtureLink {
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
            val override = listOfNotNull(
                size?.let { DeviceConfigurationOverride.ForcedSize(it) },
                fontScale?.let { DeviceConfigurationOverride.FontScale(it) }
            ).fold(DeviceConfigurationOverride { content -> content() }) { all, next -> all then next }
            DeviceConfigurationOverride(override) { MagpieTheme(ThemeMode.Light) {
                MagpieApp(
                    ThemeMode.Light, onThemeChange = {},
                    host = HostChip("Fixture Mac", HostStatus.Online),
                    sessionsDetailOpen = state.history.threadId != null,
                    sessionsContent = { navigation ->
                        CodexSessionsPage(state, actions, fixture = true, onOpenPhone = { navigation.open(Destination.Phone) })
                    }
                )
            } }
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
