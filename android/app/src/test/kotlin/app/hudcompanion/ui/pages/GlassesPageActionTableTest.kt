// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesFacts
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.PairFailure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.386a, PS-42: the action table per glasses state (`21-flows-device.md` section 3): ONE primary action per state
 * (Pair, Connect, Cancel, Disconnect), the effect caption, and the Forget card only with a stored pin (UX-DEV-29).
 */
class GlassesPageActionTableTest {
    private data class Row(
        val facts: GlassesFacts,
        val state: GlassesState,
        val action: GlassesAction?,
        val filled: Boolean,
        val caption: Int?,
    )

    private val connected = GlassesTextState.CONNECTED

    private val table =
        listOf(
            Row(pageFacts(pin = false, wish = false), GlassesState.G0_NOT_PAIRED, GlassesAction.PAIR, true, null),
            Row(
                pageFacts().copy(linkWish = false),
                GlassesState.G1_LINK_OFF,
                null,
                false,
                R.string.app_glasses_link_off_note,
            ),
            Row(
                pageFacts().copy(permissionGranted = false),
                GlassesState.G2_NO_PERMISSION,
                null,
                false,
                R.string.app_glasses_no_permission_note,
            ),
            Row(
                pageFacts().copy(adapterOn = false),
                GlassesState.G3_BLUETOOTH_OFF,
                null,
                false,
                R.string.app_glasses_bt_off_note,
            ),
            Row(
                pageFacts(driver = GlassesTextState.CONNECTING),
                GlassesState.G4_CONNECTING,
                GlassesAction.CANCEL,
                false,
                null,
            ),
            Row(
                pageFacts(driver = connected),
                GlassesState.G5_CONNECTED,
                GlassesAction.DISCONNECT,
                false,
                R.string.app_glasses_disconnect_note,
            ),
            Row(
                pageFacts(driver = connected).copy(battery = low(12)),
                GlassesState.G5L_LOW_BATTERY,
                GlassesAction.DISCONNECT,
                false,
                R.string.app_glasses_disconnect_note,
            ),
            Row(
                pageFacts(driver = connected).copy(inCase = true),
                GlassesState.G5C_IN_CASE,
                GlassesAction.DISCONNECT,
                false,
                R.string.app_glasses_disconnect_note,
            ),
            Row(
                pageFacts(driver = connected).copy(charging = true),
                GlassesState.G5D_CHARGING_IN_CASE,
                GlassesAction.DISCONNECT,
                false,
                R.string.app_glasses_disconnect_note,
            ),
            Row(pageFacts(), GlassesState.G6_AWAY, GlassesAction.CONNECT, true, R.string.app_glasses_away_note),
            Row(
                pageFacts(driver = GlassesTextState.ERROR),
                GlassesState.G6_AWAY,
                GlassesAction.CONNECT,
                true,
                R.string.app_glasses_away_note,
            ),
            Row(
                pageFacts(pin = false, wish = false, pairFailure = PairFailure.SAVE_REFUSED),
                GlassesState.G7_SAVE_FAILED,
                GlassesAction.CONNECT,
                true,
                R.string.app_glasses_save_failed_note,
            ),
            Row(
                pageFacts(pin = false, wish = false, pairFailure = PairFailure.CONNECT_FAILED),
                GlassesState.G8_ERROR,
                GlassesAction.CONNECT,
                true,
                R.string.app_glasses_error_note,
            ),
            Row(
                pageFacts(pin = false, wish = false, driver = GlassesTextState.CONNECTING),
                GlassesState.G0_NOT_PAIRED,
                GlassesAction.CANCEL,
                false,
                null,
            ),
            Row(
                pageFacts(wish = false),
                GlassesState.G9_PAIRED_IDLE,
                GlassesAction.CONNECT,
                true,
                R.string.app_glasses_idle_note,
            ),
        )

    @Test
    fun `every state shows its one primary action, its filled or outlined look and its caption`() {
        table.forEach { row ->
            val page = glassesPageModel(row.facts, forgetFailed = false)
            val what = "state ${row.state} (${row.facts.driver})"
            assertEquals(row.state, page.state, "facts reach $what")
            assertEquals(row.action, page.primary?.action, "action of $what")
            row.action?.let { assertEquals(row.filled, page.primary?.filled, "filled look of $what") }
            assertEquals(row.caption, page.caption, "caption of $what")
        }
    }

    @Test
    fun `the table covers every derived state and only G1 G2 and G3 have no action`() {
        val covered = table.map { it.state }.toSet()
        assertEquals(GlassesState.entries.toSet(), covered, "a state without a row")
        val without = table.filter { it.action == null }.map { it.state }.toSet()
        val expected = setOf(GlassesState.G1_LINK_OFF, GlassesState.G2_NO_PERMISSION, GlassesState.G3_BLUETOOTH_OFF)
        assertEquals(expected, without)
    }

    @Test
    fun `the primary labels are Pair glasses, Connect, Cancel and Disconnect`() {
        fun label(row: Int) = glassesPageModel(table[row].facts, false).primary?.label
        assertEquals(R.string.app_glasses_pair, label(0))
        assertEquals(R.string.app_glasses_cancel, label(4))
        assertEquals(R.string.app_glasses_disconnect, label(5))
        assertEquals(R.string.app_glasses_connect, label(9))
    }

    @Test
    fun `the Forget card shows with a stored pin and never without one`() {
        table.forEach { row ->
            val page = glassesPageModel(row.facts, forgetFailed = false)
            assertEquals(row.facts.pinStored, page.forgetShown, "Forget card of state ${row.state}")
        }
        val withoutPin = table.filter { !it.facts.pinStored }
        assertTrue(withoutPin.isNotEmpty() && withoutPin.none { glassesPageModel(it.facts, false).forgetShown })
    }

    @Test
    fun `no pin reads No glasses paired and a pin reads Even G2`() {
        assertEquals(R.string.app_glasses_none, glassesPageModel(pageFacts(pin = false), false).name)
        assertEquals(R.string.app_glasses_name_g2, glassesPageModel(pageFacts(), false).name)
        assertEquals(R.string.app_home_glasses_none, glassesPageModel(pageFacts(pin = false), false).word)
    }

    @Test
    fun `the battery line shows only while connected, low in the critical mark, and a bar shows while connecting`() {
        val ok = BatteryPill.Level(87, low = false, charging = false)
        val on = glassesPageModel(pageFacts(driver = connected).copy(battery = ok), false)
        assertEquals(GlassesBatteryLine(87, low = false), on.battery)
        val lowOne = glassesPageModel(pageFacts(driver = connected).copy(battery = low(12)), false)
        assertEquals(GlassesBatteryLine(12, low = true), lowOne.battery)
        assertNull(glassesPageModel(pageFacts().copy(battery = ok), false).battery, "no battery line while away")
        assertNull(glassesPageModel(pageFacts(driver = connected), false).battery, "unknown level: no line")
        assertTrue(glassesPageModel(pageFacts(driver = GlassesTextState.CONNECTING), false).connecting)
        assertTrue(glassesPageModel(pageFacts(pin = false, driver = GlassesTextState.CONNECTING), false).connecting)
        assertFalse(glassesPageModel(pageFacts(pin = false), false).connecting, "an idle first pairing: no bar")
        assertFalse(glassesPageModel(pageFacts(driver = connected), false).connecting)
    }

    @Test
    fun `a failed forget shows its line only while a pin may still be stored`() {
        assertTrue(glassesPageModel(pageFacts(), forgetFailed = true).forgetFailed)
        assertFalse(glassesPageModel(pageFacts(pin = false), forgetFailed = true).forgetFailed)
        assertFalse(glassesPageModel(pageFacts(), forgetFailed = false).forgetFailed)
    }
}
