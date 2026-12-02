package com.andychen.magpie_android.codex

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andychen.magpie.shared.codex.CodexController
import com.andychen.magpie_android.phone.PhoneIdentity
import com.andychen.magpie_android.phone.PhonePairing
import com.andychen.magpie_android.phone.PhoneRelaySession
import com.andychen.magpie_android.ui.MagpieApp
import com.andychen.magpie_android.ui.ThemeMode
import com.andychen.magpie_android.ui.theme.MagpieTheme
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in lab only. It never reads or replaces the installed application's pairing. */
@RunWith(AndroidJUnit4::class)
class CodexHostIntegrationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun originalSessionContinuesThroughTheEncryptedPhoneConnection() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("codex_lab") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".continuationtest"))
        val configFile = File(context.filesDir, "codex-lab.json")
        val config = Json.parseToJsonElement(configFile.readText()).jsonObject
        configFile.delete()
        fun field(name: String) = config.getValue(name).jsonPrimitive.content
        val pairing = PhonePairing.parse(field("pairing"))
        val session = PhoneRelaySession(PhoneRelaySession.client(), pairing.offer)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sessions = MutableStateFlow<PhoneRelaySession?>(null)
        val controller = CodexController(PhoneCodexLink(sessions, scope) { error("lab authorization lost") },
            CodexFixtureStore(), { System.currentTimeMillis() }) { UUID.randomUUID().toString() }
        try {
            runBlocking {
                session.handshake()
                session.authorize(PhoneIdentity.generate(), pairing.ticket, "Android continuation integration test")
            }
            sessions.value = session
            val actions = controller.actions()
            compose.setContent {
                var state by remember { mutableStateOf(controller.state) }
                DisposableEffect(controller) {
                    val binding = controller.observe { state = it }
                    controller.start()
                    onDispose { binding.cancel() }
                }
                MagpieTheme(ThemeMode.Light) {
                    MagpieApp(ThemeMode.Light, onThemeChange = {}, sessionsShowDemo = false, startOnSessions = true,
                        sessionsContent = { CodexSessionsPage(state, actions, fixture = false, onOpenPhone = {}) }) {}
                }
            }
            compose.waitUntil(60_000) { controller.state.sessions.sessions.any { it.id == field("threadId") } }
            val title = controller.state.sessions.sessions.single { it.id == field("threadId") }.title
            compose.onNodeWithText(title).performClick()
            compose.waitUntil(60_000) { compose.onAllNodesWithText(field("seedAnswer")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("codex_input").performTextInput(field("followUp"))
            compose.onNodeWithTag("codex_send").performClick()
            compose.waitUntil(120_000) { compose.onAllNodesWithText(field("expectedAnswer")).fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(30_000) { controller.state.send == null }
            check(controller.state.history.entries.count { it.text == field("followUp") } == 1)
            check(controller.state.history.entries.count { it.text == field("expectedAnswer") } == 1)
        } finally {
            controller.close()
            sessions.value = null
            session.close()
            scope.cancel()
            configFile.delete()
        }
    }
}
