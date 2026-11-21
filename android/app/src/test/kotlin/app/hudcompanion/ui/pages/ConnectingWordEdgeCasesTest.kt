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
 * QA T1.386d edge cases from the spec words ruling (`21-flows-device.md` 3.1): Connecting is read for G0 and no other
 * state; every other state keeps its own word whatever the pairing flag says; the pairing flag does not reach the
 * battery lines; a stored pin keeps the older G4 behaviour; the failure states read their own words.
 */
class ConnectingWordEdgeCasesTest {
    private val connecting = R.string.app_home_glasses_connecting

    private fun tileWord(
        state: GlassesState,
        pairing: Boolean,
    ) = glassesTile(HomeFacts(LinkRowState.UP, null, state, BatteryPill.None, pairing = pairing)).state

    @Test
    fun `the pairing flag turns the word to Connecting for G0 and for no other state`() {
        val changed = GlassesState.entries.filter { tileWord(it, pairing = true) != tileWord(it, pairing = false) }
        assertEquals(listOf(GlassesState.G0_NOT_PAIRED), changed)
        assertEquals(connecting, tileWord(GlassesState.G0_NOT_PAIRED, pairing = true))
    }

    @Test
    fun `every non-G0 state keeps its own word with the pairing flag set`() {
        val expected =
            mapOf(
                GlassesState.G1_LINK_OFF to R.string.app_home_glasses_disconnected,
                GlassesState.G2_NO_PERMISSION to R.string.app_glasses_reason_no_permission_short,
                GlassesState.G3_BLUETOOTH_OFF to R.string.app_glasses_reason_bt_off_short,
                GlassesState.G4_CONNECTING to connecting,
                GlassesState.G5_CONNECTED to R.string.app_home_glasses_connected,
                GlassesState.G5C_IN_CASE to R.string.app_home_glasses_in_case,
                GlassesState.G5D_CHARGING_IN_CASE to R.string.app_home_glasses_charging_in_case,
                GlassesState.G5L_LOW_BATTERY to R.string.app_home_glasses_connected,
                GlassesState.G6_AWAY to R.string.app_home_glasses_disconnected,
                GlassesState.G7_SAVE_FAILED to R.string.app_glasses_reason_error_short,
                GlassesState.G8_ERROR to R.string.app_glasses_reason_error_short,
                GlassesState.G9_PAIRED_IDLE to R.string.app_home_glasses_disconnected,
            )
        assertEquals(GlassesState.entries.toSet() - GlassesState.G0_NOT_PAIRED, expected.keys)
        expected.forEach { (state, word) -> assertEquals(word, tileWord(state, pairing = true), state.id) }
    }

    @Test
    fun `the page and the tile agree on the word for every driver state with no pin`() {
        GlassesTextState.entries.forEach { driver ->
            val facts = pageFacts(pin = false, driver = driver)
            val state = deriveGlassesState(facts)
            val tile = HomeFacts(LinkRowState.UP, null, state, BatteryPill.None, pairing = isConnecting(state, facts))
            assertEquals(glassesPageModel(facts, false).word, glassesTile(tile).state, driver.name)
        }
    }

    @Test
    fun `with no pin only the CONNECTING driver reads Connecting, DISCONNECTED RELEASED and ERROR do not`() {
        // CONNECTED before the pin is written is left out on purpose: spec 3.1 names it, the task text does not
        val words =
            (GlassesTextState.entries - GlassesTextState.CONNECTED).filter {
                glassesPageModel(pageFacts(pin = false, driver = it), false).word == connecting
            }
        assertEquals(listOf(GlassesTextState.CONNECTING), words)
    }

    @Test
    fun `with a pin a connect reads Connecting as before and the bar runs, other drivers do not`() {
        val busy = glassesPageModel(pageFacts(pin = true, driver = GlassesTextState.CONNECTING), false)
        assertEquals(GlassesState.G4_CONNECTING, busy.state)
        assertEquals(connecting, busy.word)
        assertTrue(busy.connecting)
        assertNull(busy.caption, "G4: no caption under the bar")
        val idle = glassesPageModel(pageFacts(pin = true, wish = false), false)
        assertEquals(GlassesState.G9_PAIRED_IDLE, idle.state)
        assertEquals(R.string.app_home_glasses_disconnected, idle.word)
        assertFalse(idle.connecting)
    }

    @Test
    fun `with a pin and the wish still on, a dropped link reads Not connected and not Connecting`() {
        val away = glassesPageModel(pageFacts(pin = true, wish = true, driver = GlassesTextState.DISCONNECTED), false)
        assertEquals(GlassesState.G6_AWAY, away.state)
        assertEquals(R.string.app_home_glasses_disconnected, away.word)
        assertFalse(away.connecting)
    }

    @Test
    fun `a Connecting tile with a case level and a glasses reading still draws no battery line`() {
        val reading = BatteryPill.Level(55, low = false, charging = false)
        val tile = HomeFacts(LinkRowState.UP, null, GlassesState.G0_NOT_PAIRED, reading, caseLevel = 30, pairing = true)
        val words = glassesTile(tile)
        assertEquals(connecting, words.state)
        assertEquals(emptyList<BatteryLine>(), words.lines)
    }

    @Test
    fun `the pairing flag defaults to off, so a Home built without it reads Not paired in G0`() {
        val plain = HomeFacts(LinkRowState.UP, null, GlassesState.G0_NOT_PAIRED, BatteryPill.None)
        assertFalse(plain.pairing)
        assertEquals(R.string.app_home_glasses_none, glassesTile(plain).state)
    }

    @Test
    fun `the Home link row state does not change the word`() {
        LinkRowState.entries.forEach { link ->
            val facts = HomeFacts(link, null, GlassesState.G0_NOT_PAIRED, BatteryPill.None, pairing = true)
            assertEquals(connecting, glassesTile(facts).state, link.name)
        }
    }
}
