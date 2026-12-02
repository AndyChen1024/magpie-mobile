package com.andychen.magpie_android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.andychen.magpie_android.codex.CodexBackend
import com.andychen.magpie_android.codex.CodexPendingFileStore
import com.andychen.magpie_android.codex.CodexSessionsRoute
import com.andychen.magpie_android.codex.CodexViewModel
import com.andychen.magpie_android.codex.PhoneCodexLink
import com.andychen.magpie_android.codex.codexFixtureBackend
import com.andychen.magpie_android.phone.PhoneConnectionPage
import com.andychen.magpie_android.phone.PhoneConnectionViewModel
import com.andychen.magpie_android.phone.PhoneStatus
import com.andychen.magpie_android.ui.MagpieApp
import com.andychen.magpie_android.ui.ThemeMode
import com.andychen.magpie_android.ui.theme.MagpieTheme
import com.andychen.magpie_android.usage.LanUsageRoute
import com.andychen.magpie_android.usage.LanUsageViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val preferences = getPreferences(MODE_PRIVATE)
        val usage by viewModels<LanUsageViewModel>()
        val phone = ViewModelProvider(this, PhoneConnectionViewModel.Factory)[PhoneConnectionViewModel::class.java]
        usage.bindPhone(phone)
        // Debug builds can open the Sessions tab on scripted data. See CodexFixture.kt.
        val fixture = if (BuildConfig.DEBUG) codexFixtureBackend(intent) else null
        val codex = ViewModelProvider(this, object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T = checkNotNull(modelClass.cast(
                CodexViewModel(fixture ?: CodexBackend(
                    link = { scope -> PhoneCodexLink(phone.session, scope, phone::confirmAuthorization) },
                    store = CodexPendingFileStore(noBackupFilesDir)
                ))
            ))
        })[if (fixture == null) "codex" else "codex-fixture", CodexViewModel::class.java]
        setContent {
            var theme by remember {
                val savedTheme = preferences.getString("theme", null)
                mutableStateOf(ThemeMode.entries.firstOrNull { it.name == savedTheme } ?: ThemeMode.System)
            }
            val phoneState by phone.state.collectAsStateWithLifecycle()
            val paired = phoneState.status != PhoneStatus.Unpaired && phoneState.status != PhoneStatus.AuthorizationLost
            MagpieTheme(theme) {
                MagpieApp(
                    theme = theme,
                    onThemeChange = { selected ->
                        theme = selected
                        preferences.edit { putString("theme", selected.name) }
                    },
                    phoneContent = { PhoneConnectionPage(phone) },
                    sessionsContent = { openPhone ->
                        CodexSessionsRoute(codex, phoneState.status, fixture = fixture != null, onOpenPhone = openPhone)
                    },
                    sessionsShowDemo = fixture == null && !paired,
                    startOnSessions = fixture != null,
                    usageContent = { openPhone -> LanUsageRoute(usage, onOpenPhone = openPhone) }
                )
            }
        }
    }
}
