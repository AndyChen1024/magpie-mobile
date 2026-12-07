package com.andychen.magpie_android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andychen.magpie_android.codex.CodexBackend
import com.andychen.magpie_android.codex.CodexSessionsRoute
import com.andychen.magpie_android.codex.FixtureOnlyNotice
import com.andychen.magpie_android.codex.CodexViewModel
import com.andychen.magpie_android.codex.InMemoryThreadMemory
import com.andychen.magpie_android.codex.codexFixtureBackend
import com.andychen.magpie_android.phone.PhoneConnectionPage
import com.andychen.magpie_android.phone.PhoneConnectionViewModel
import com.andychen.magpie_android.phone.PhoneOwner
import com.andychen.magpie_android.phone.PhoneStatus
import com.andychen.magpie_android.ui.Destination
import com.andychen.magpie_android.ui.HostChip
import com.andychen.magpie_android.ui.HostStatus
import com.andychen.magpie_android.ui.MagpieApp
import com.andychen.magpie_android.ui.PairingCompletionDialog
import com.andychen.magpie_android.ui.RootPage
import com.andychen.magpie_android.ui.RootPageChoices
import com.andychen.magpie_android.ui.ThemeMode
import com.andychen.magpie_android.ui.WorkbenchPreferences
import com.andychen.magpie_android.ui.rememberWorkbenchNavigator
import com.andychen.magpie_android.ui.theme.MagpieTheme
import com.andychen.magpie_android.usage.ManualUsageRoute
import com.andychen.magpie_android.usage.PairedUsageRoute
import com.andychen.magpie_android.usage.LanUsageViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val preferences = getPreferences(MODE_PRIVATE)
        // Debug builds can open the Sessions tab on scripted data. See CodexFixture.kt.
        val fixture = if (BuildConfig.DEBUG) codexFixtureBackend(intent) else null
        if (fixture != null) {
            showFixture(fixture, preferences)
            return
        }
        val workbench = WorkbenchPreferences(getSharedPreferences(WorkbenchPreferences.FILE, MODE_PRIVATE))
        val usage by viewModels<LanUsageViewModel>()
        val phone = ViewModelProvider(this, PhoneConnectionViewModel.Factory)[PhoneConnectionViewModel::class.java]
        usage.bindPhone(phone)
        val codex = ViewModelProvider(this, object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T = checkNotNull(modelClass.cast(
                CodexViewModel(CodexViewModel.phoneBackend(phone, noBackupFilesDir), workbench)
            ))
        })["codex", CodexViewModel::class.java]
        codex.followPhone(phone)

        setContent {
            var theme by remember {
                val savedTheme = preferences.getString("theme", null)
                mutableStateOf(ThemeMode.entries.firstOrNull { it.name == savedTheme } ?: ThemeMode.System)
            }
            val phoneState by phone.state.collectAsStateWithLifecycle()
            val owner by phone.owner.collectAsStateWithLifecycle()
            val hostName by phone.hostName.collectAsStateWithLifecycle()
            val completion by phone.completion.collectAsStateWithLifecycle()
            val codexState by codex.state.collectAsStateWithLifecycle()
            val navigator = rememberWorkbenchNavigator()
            val host = HostChip.of(phoneState, hostName)

            // Which root page each Mac opens on. Only the two Mac digests and a page name survive recreation.
            val choices = rememberSaveable(saver = listSaver<RootPageChoices, String?>(
                save = { listOf(it.appliedHost, it.earlyChoice?.name) },
                restore = { saved ->
                    RootPageChoices(workbench, saved[0], saved[1]?.let { name -> RootPage.entries.firstOrNull { it.name == name } })
                }
            )) { RootPageChoices(workbench) }
            val hostKey = owner?.hostKey
            LaunchedEffect(hostKey) {
                // Another Mac must not keep the previous Mac's page. Pages open above the root stay, such as Connect Phone.
                choices.onHost(hostKey)?.let(navigator::restoreRoot)
            }

            MagpieTheme(theme) {
                MagpieApp(
                    theme = theme,
                    onThemeChange = { selected ->
                        theme = selected
                        preferences.edit { putString("theme", selected.name) }
                    },
                    navigator = navigator,
                    host = host,
                    onRootChosen = { page -> choices.onChosen(owner?.hostKey, page) },
                    sessionsDetailOpen = codexState?.state?.history?.threadId != null,
                    phoneContent = { PhoneConnectionPage(phone) },
                    manualUsageContent = { ManualUsageRoute(usage, onOpenDemo = { navigator.open(Destination.UsageDemo) }) },
                    sessionsContent = { actions ->
                        CodexSessionsRoute(codex, phoneState.status, host, fixture = false, navigation = actions)
                    },
                    usageContent = { actions, covered ->
                        PairedUsageRoute(
                            usage,
                            active = Destination.ManualUsage !in navigator.stack && Destination.UsageDemo !in navigator.stack,
                            covered = covered,
                            host = host,
                            onOpenPhone = { actions.open(Destination.Phone) },
                            onOpenManual = { actions.open(Destination.ManualUsage) },
                            onOpenDemo = { actions.open(Destination.UsageDemo) }
                        )
                    }
                )
                completion?.let { done ->
                    PairingCompletionDialog(
                        hostName = done.hostName,
                        onChoose = { page ->
                            // The person's answer: this Mac opens on that page from now on.
                            choices.onPairingChoice(done.owner.hostKey, page)
                            navigator.showRoot(page)
                            phone.consumeCompletion(done.id)
                        },
                        onDismiss = {
                            // Back to where Connect Phone was opened from. Nothing is written.
                            navigator.close(Destination.Phone)
                            phone.consumeCompletion(done.id)
                        }
                    )
                }
            }
        }
    }

    /**
     * Scripted Codex data only. The real pairing, its Mac, usage and Manual
     * HTTPS are never created here, so a fixture run cannot reach the person's Mac.
     */
    private fun showFixture(fixture: CodexBackend, preferences: android.content.SharedPreferences) {
        val codex = ViewModelProvider(this, object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                checkNotNull(modelClass.cast(CodexViewModel({ _, _ -> fixture }, InMemoryThreadMemory())))
        })["codex-fixture", CodexViewModel::class.java]
        codex.bind(FIXTURE_OWNER)
        setContent {
            var theme by remember {
                val savedTheme = preferences.getString("theme", null)
                mutableStateOf(ThemeMode.entries.firstOrNull { it.name == savedTheme } ?: ThemeMode.System)
            }
            val codexState by codex.state.collectAsStateWithLifecycle()
            val host = HostChip(getString(R.string.codex_fixture_host), HostStatus.Online)
            MagpieTheme(theme) {
                MagpieApp(
                    theme = theme,
                    onThemeChange = { theme = it },
                    host = host,
                    sessionsDetailOpen = codexState?.state?.history?.threadId != null,
                    phoneContent = { FixtureOnlyNotice() },
                    manualUsageContent = { FixtureOnlyNotice() },
                    sessionsContent = { actions ->
                        CodexSessionsRoute(codex, PhoneStatus.Connected, host, fixture = true, navigation = actions)
                    },
                    usageContent = { _, _ -> FixtureOnlyNotice() }
                )
            }
        }
    }

    private companion object {
        val FIXTURE_OWNER = PhoneOwner("fixture", "fixture")
    }
}
