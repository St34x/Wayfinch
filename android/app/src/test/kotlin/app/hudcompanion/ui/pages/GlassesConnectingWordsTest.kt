// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.state.deriveGlassesState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.386d, the Connecting words of the first pairing connect (`10-phone-screens.md` PS-42 rows 1 and 3,
 * `21-flows-device.md` 3.1): with no pin and the driver CONNECTING the PS-42 state line and the Home glasses tile
 * both read `app_home_glasses_connecting` while the derived state stays G0; scan, list and G0 idle keep "Not paired".
 */
class GlassesConnectingWordsTest {
    private val connecting = R.string.app_home_glasses_connecting
    private val notPaired = R.string.app_home_glasses_none

    private fun tile(
        pin: Boolean,
        driver: GlassesTextState,
    ): TileWords {
        val facts = pageFacts(pin = pin, driver = driver)
        val state = deriveGlassesState(facts)
        val pairing = isConnecting(state, facts)
        return glassesTile(HomeFacts(LinkRowState.UP, null, state, BatteryPill.None, pairing = pairing))
    }

    @Test
    fun `PS-42 reads Connecting under the bar during the first pairing connect, still G0`() {
        val page = glassesPageModel(pageFacts(pin = false, driver = GlassesTextState.CONNECTING), forgetFailed = false)
        assertEquals(GlassesState.G0_NOT_PAIRED, page.state, "no pin: the derived state stays G0")
        assertTrue(page.connecting, "the bar")
        assertEquals(connecting, page.word, "the word under the bar is Connecting, not Not paired")
        assertNull(page.caption, "G0 shows no caption")
    }

    @Test
    fun `PS-42 keeps Not paired for G0 idle, with no bar and no caption`() {
        val page = glassesPageModel(pageFacts(pin = false), forgetFailed = false)
        assertEquals(notPaired, page.word)
        assertFalse(page.connecting)
        assertNull(page.caption)
    }

    @Test
    fun `PS-42 with a pin keeps its own words, Connecting only in G4`() {
        val busy = glassesPageModel(pageFacts(driver = GlassesTextState.CONNECTING), forgetFailed = false)
        assertEquals(GlassesState.G4_CONNECTING, busy.state)
        assertEquals(connecting, busy.word)
        assertEquals(R.string.app_home_glasses_disconnected, glassesPageModel(pageFacts(), false).word)
    }

    @Test
    fun `the Home tile reads Connecting during the first pairing connect, and the mirror and quick row stay hidden`() {
        val words = tile(pin = false, driver = GlassesTextState.CONNECTING)
        assertEquals(connecting, words.state)
        assertTrue(words.lines.isEmpty(), "no battery lines")
        assertFalse(previewShown(GlassesState.G0_NOT_PAIRED), "G0: mirror and quick row hidden")
    }

    @Test
    fun `the Home tile keeps Not paired for G0 idle and for a pairing flag outside G0 the state word wins`() {
        assertEquals(notPaired, tile(pin = false, driver = GlassesTextState.DISCONNECTED).state)
        val away = HomeFacts(LinkRowState.UP, null, GlassesState.G6_AWAY, BatteryPill.None, pairing = true)
        assertEquals(R.string.app_home_glasses_disconnected, glassesTile(away).state)
        val idle = HomeFacts(LinkRowState.UP, null, GlassesState.G0_NOT_PAIRED, BatteryPill.None)
        assertEquals(notPaired, glassesTile(idle).state, "the default is no pairing")
    }

    @Test
    fun `Connecting is one shared resource for the page and the tile`() {
        val page = glassesPageModel(pageFacts(pin = false, driver = GlassesTextState.CONNECTING), false)
        assertEquals(tile(pin = false, driver = GlassesTextState.CONNECTING).state, page.word)
    }
}
