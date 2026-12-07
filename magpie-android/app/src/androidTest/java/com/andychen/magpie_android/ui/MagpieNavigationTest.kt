package com.andychen.magpie_android.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andychen.magpie_android.R
import com.andychen.magpie_android.ui.theme.MagpieTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class MagpieNavigationTest {
    @get:Rule val compose = createComposeRule()

    private fun label(id: Int, vararg args: Any) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    @Test
    fun twoRootPagesShareTheHostBarAndManageOpensPagesThatGoBack() {
        val chosen = mutableListOf<RootPage>()
        val size = mutableStateOf(DpSize(390.dp, 844.dp))
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size.value)) {
                MagpieTheme(ThemeMode.Light) {
                    MagpieApp(
                        ThemeMode.Light, onThemeChange = {},
                        host = HostChip("Studio Mac", HostStatus.Online),
                        onRootChosen = { chosen += it },
                        phoneContent = { Text("Phone fixture") },
                        sessionsContent = { Text("Sessions fixture") },
                        usageContent = { _, _ -> Text("Usage fixture") }
                    )
                }
            }
        }
        // A first run opens Sessions.
        compose.onNodeWithText("Sessions fixture").assertIsDisplayed()
        compose.onNodeWithTag("nav_sessions").assertIsSelected()
        compose.onNodeWithTag("nav_sidebar").assertDoesNotExist()
        // The host button is read as one sentence: name, status and what it opens.
        compose.onNodeWithTag("host_button")
            .assert(hasContentDescription(label(R.string.host_button, "Studio Mac", label(R.string.host_online))))

        // One tap reaches Usage. That tap is the person's choice.
        compose.onNodeWithTag("nav_usage").performClick()
        compose.onNodeWithText("Usage fixture").assertIsDisplayed()
        compose.onNodeWithTag("nav_usage").assertIsSelected()
        compose.onNodeWithTag("nav_sessions").assertIsNotSelected()
        compose.runOnIdle { assertEquals(listOf(RootPage.Usage), chosen) }

        // The host button opens Connect Phone above Usage and Back returns to it. Nothing is chosen.
        compose.onNodeWithTag("host_button").performClick()
        compose.onNodeWithText("Phone fixture").assertIsDisplayed()
        compose.onNodeWithTag("nav_usage").assertDoesNotExist()
        compose.onNodeWithTag("page_back").performClick()
        compose.onNodeWithText("Usage fixture").assertIsDisplayed()

        // Manage lists the other pages with their sample-data marks, and closes once one is chosen.
        compose.onNodeWithTag("nav_manage").performClick()
        val menu = hasAnyAncestor(hasTestTag("nav_directory_menu"))
        compose.onNode(hasText(label(R.string.manual_usage_title)) and menu).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText(label(R.string.settings)) and menu).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText(label(R.string.agents)) and menu).performScrollTo().performClick()
        compose.onNodeWithTag("nav_directory_menu").assertDoesNotExist()
        compose.onNodeWithTag("page_Agents").assertIsDisplayed()
        compose.onNodeWithTag("page_back").performClick()
        compose.onNodeWithText("Usage fixture").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(RootPage.Usage), chosen) }

        // A short landscape window keeps the bottom bar. A wide, tall one lists the same pages in a sidebar.
        compose.runOnIdle { size.value = DpSize(840.dp, 390.dp) }
        compose.onNodeWithTag("nav_sidebar").assertDoesNotExist()
        compose.onNodeWithTag("nav_usage").assertIsSelected()
        compose.runOnIdle { size.value = DpSize(800.dp, 1000.dp) }
        compose.onNodeWithTag("nav_manage").assertDoesNotExist()
        compose.onNodeWithTag("nav_sidebar").assertIsDisplayed()
        compose.onNode(hasText(label(R.string.usage)) and hasAnyAncestor(hasTestTag("nav_sidebar"))).assertIsSelected()
        compose.onNodeWithText("Usage fixture").assertIsDisplayed()
        compose.onNode(hasText(label(R.string.sessions)) and hasAnyAncestor(hasTestTag("nav_sidebar"))).performClick()
        compose.onNodeWithText("Sessions fixture").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(RootPage.Usage, RootPage.Sessions), chosen) }
    }

    @Test
    fun anOpenSessionReplacesTheGlobalBarsAndARestoredRootKeepsTheOpenPage() {
        val detail = mutableStateOf(false)
        val navigator = WorkbenchNavigator(RootPage.Sessions)
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(390.dp, 844.dp))) {
                MagpieTheme(ThemeMode.Dark) {
                    MagpieApp(
                        ThemeMode.Dark, onThemeChange = {}, navigator = navigator,
                        sessionsDetailOpen = detail.value,
                        phoneContent = { Text("Phone fixture") },
                        sessionsContent = { Text("Sessions fixture") },
                        usageContent = { _, _ -> Text("Usage fixture") }
                    )
                }
            }
        }
        compose.onNodeWithTag("host_button").assert(hasContentDescription(label(R.string.host_button_unpaired)))
        compose.runOnIdle { detail.value = true }
        compose.onNodeWithTag("nav_sessions").assertDoesNotExist()
        compose.onNodeWithTag("host_button").assertDoesNotExist()
        compose.onNodeWithText("Sessions fixture").assertIsDisplayed()

        // A Mac's saved page applied while Connect Phone is open does not close Connect Phone.
        compose.runOnIdle {
            detail.value = false
            navigator.open(Destination.Phone)
            navigator.restoreRoot(RootPage.Usage)
        }
        compose.onNodeWithText("Phone fixture").assertIsDisplayed()
        compose.onNodeWithTag("page_back").performClick()
        compose.onNodeWithText("Usage fixture").assertIsDisplayed()
        compose.onNodeWithTag("nav_usage").assertIsSelected()
    }
}
