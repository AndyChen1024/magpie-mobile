package com.andychen.magpie_android.ui

import android.content.SharedPreferences
import androidx.core.content.edit
import com.andychen.magpie_android.codex.CodexThreadMemory

/** The two places the phone opens on: the paired Mac's sessions or its usage. */
internal enum class RootPage { Sessions, Usage }

/** Where each Mac's last chosen root page is kept. */
internal interface RootPagePreferences {
    fun rootPage(hostKey: String): RootPage?
    fun setRootPage(hostKey: String, page: RootPage)
}

/**
 * Decides which root page a Mac opens on. Only explicit choices are stored:
 * a root tab the person tapped, or the answer to the pairing result. A tap
 * made before the Mac is known is kept in memory and stored once it is. The
 * first Mac known in this run opens on its stored page. Changing to another
 * Mac opens that Mac's stored page, or Sessions when it has none, so one
 * Mac's choice never carries over to another.
 */
internal class RootPageChoices(
    private val preferences: RootPagePreferences,
    appliedHost: String? = null,
    earlyChoice: RootPage? = null,
) {
    /** The Mac whose page was last applied in this run, kept across recreation. */
    var appliedHost: String? = appliedHost
        private set
    var earlyChoice: RootPage? = earlyChoice
        private set

    /** The saved pairing's Mac is now [hostKey]. Returns the root page to show, or null to keep the current one. */
    fun onHost(hostKey: String?): RootPage? {
        if (hostKey == null || hostKey == appliedHost) return null
        val switching = appliedHost != null
        appliedHost = hostKey
        val early = earlyChoice
        earlyChoice = null
        if (!switching && early != null) {
            preferences.setRootPage(hostKey, early)
            return early
        }
        return preferences.rootPage(hostKey) ?: RootPage.Sessions
    }

    /** The person tapped a root page. */
    fun onChosen(hostKey: String?, page: RootPage) {
        if (hostKey == null) earlyChoice = page else preferences.setRootPage(hostKey, page)
    }

    /** The person answered the pairing result for [hostKey]. */
    fun onPairingChoice(hostKey: String, page: RootPage) {
        appliedHost = hostKey
        earlyChoice = null
        preferences.setRootPage(hostKey, page)
    }
}

/**
 * Per-Mac choices that outlive the process. Keys use the trusted Mac's digest,
 * never its name or address. Only explicit choices are written here.
 */
internal class WorkbenchPreferences(private val preferences: SharedPreferences) : CodexThreadMemory, RootPagePreferences {
    override fun rootPage(hostKey: String): RootPage? =
        preferences.getString("root.$hostKey", null)?.let { name -> RootPage.entries.firstOrNull { it.name == name } }

    override fun setRootPage(hostKey: String, page: RootPage) {
        if (rootPage(hostKey) != page) preferences.edit { putString("root.$hostKey", page.name) }
    }

    override fun lastThread(hostKey: String): String? = preferences.getString("thread.$hostKey", null)

    override fun rememberThread(hostKey: String, threadId: String) {
        preferences.edit { putString("thread.$hostKey", threadId) }
    }

    override fun forgetThread(hostKey: String) {
        if (preferences.contains("thread.$hostKey")) preferences.edit { remove("thread.$hostKey") }
    }

    companion object {
        const val FILE = "workbench"
    }
}
