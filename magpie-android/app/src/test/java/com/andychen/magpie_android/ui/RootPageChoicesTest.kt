package com.andychen.magpie_android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RootPageChoicesTest {
    private class Stored : RootPagePreferences {
        val pages = HashMap<String, RootPage>()
        var writes = 0
        override fun rootPage(hostKey: String): RootPage? = pages[hostKey]
        override fun setRootPage(hostKey: String, page: RootPage) {
            writes++
            pages[hostKey] = page
        }
    }

    @Test
    fun aFirstRunOpensSessionsAndOnlyExplicitChoicesAreStored() {
        val stored = Stored()
        val choices = RootPageChoices(stored)
        assertNull(choices.onHost(null))
        assertEquals(RootPage.Sessions, choices.onHost("h1"))
        // Reconnecting, reading the Mac name or returning to the app reports the same Mac again.
        assertNull(choices.onHost("h1"))
        assertEquals(0, stored.writes)

        choices.onChosen("h1", RootPage.Usage)
        assertEquals(RootPage.Usage, stored.pages["h1"])
        // A new run of the app opens this Mac on Usage.
        assertEquals(RootPage.Usage, RootPageChoices(stored).onHost("h1"))
    }

    @Test
    fun aTapBeforeTheMacIsKnownWinsOverTheStoredPage() {
        val stored = Stored().apply { pages["h1"] = RootPage.Sessions }
        val choices = RootPageChoices(stored)
        choices.onChosen(null, RootPage.Usage)
        assertEquals(RootPage.Usage, choices.onHost("h1"))
        assertEquals(RootPage.Usage, stored.pages["h1"])
    }

    @Test
    fun anotherMacNeverInheritsThePreviousMacsPage() {
        val stored = Stored()
        val choices = RootPageChoices(stored)
        choices.onHost("h1")
        choices.onChosen("h1", RootPage.Usage)

        // A Mac with no stored page opens Sessions, not the page chosen for the previous Mac.
        assertEquals(RootPage.Sessions, choices.onHost("h2"))
        assertNull(stored.pages["h2"])
        choices.onPairingChoice("h2", RootPage.Usage)
        assertEquals(RootPage.Usage, stored.pages["h2"])

        choices.onChosen("h2", RootPage.Sessions)
        assertEquals(RootPage.Usage, choices.onHost("h1"))
        assertEquals(RootPage.Sessions, choices.onHost("h2"))
        assertEquals(RootPage.Usage, stored.pages["h1"])
    }

    @Test
    fun anEarlyTapDoesNotCarryOverToALaterMac() {
        val stored = Stored()
        val choices = RootPageChoices(stored)
        choices.onHost("h1")
        // Briefly without a known Mac, for example while a new pairing is being saved.
        choices.onChosen(null, RootPage.Usage)
        assertEquals(RootPage.Sessions, choices.onHost("h2"))
        assertNull(stored.pages["h2"])
        assertNull(choices.earlyChoice)
    }

    @Test
    fun recreationKeepsTheAppliedMacSoTheRestoredPageIsNotReplaced() {
        val stored = Stored().apply { pages["h1"] = RootPage.Sessions }
        val restored = RootPageChoices(stored, appliedHost = "h1")
        assertNull(restored.onHost("h1"))
    }
}
