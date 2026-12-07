package com.andychen.magpie_android.codex

import android.content.Intent
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andychen.magpie_android.MainActivity
import com.andychen.magpie_android.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A scripted Codex run never shows or reaches the person's paired Mac. */
@RunWith(AndroidJUnit4::class)
class CodexFixtureLaunchTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun label(id: Int, vararg args: Any) = context.getString(id, *args)

    @Test
    fun everyPathOutsideTheScriptedSessionsSaysItDoesNotConnect() {
        val intent = Intent(context, MainActivity::class.java).putExtra("codex_fixture", true)
        ActivityScenario.launch<MainActivity>(intent).use {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Fixture · Plan the Android UI").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("host_button").assert(
                hasContentDescription(label(R.string.host_button, label(R.string.codex_fixture_host), label(R.string.host_online)))
            )

            compose.onNodeWithTag("nav_usage").performClick()
            compose.onNodeWithTag("fixture_only").assertIsDisplayed()
            compose.onNodeWithTag("usage_paired_state").assertDoesNotExist()

            compose.onNodeWithTag("host_button").performClick()
            compose.onNodeWithTag("page_Phone").assertIsDisplayed()
            compose.onNodeWithTag("fixture_only").assertIsDisplayed()
            compose.onNodeWithTag("phone_scan").assertDoesNotExist()
            compose.onNodeWithTag("phone_status").assertDoesNotExist()
            compose.onNodeWithTag("page_back").performClick()

            compose.onNodeWithTag("nav_manage").performClick()
            compose.onNode(hasText(label(R.string.manual_usage_title)) and hasAnyAncestor(hasTestTag("nav_directory_menu")))
                .performScrollTo().performClick()
            compose.onNodeWithTag("page_ManualUsage").assertIsDisplayed()
            compose.onNodeWithTag("fixture_only").assertIsDisplayed()
            compose.onNodeWithTag("lan_usage_list").assertDoesNotExist()
        }
    }
}
