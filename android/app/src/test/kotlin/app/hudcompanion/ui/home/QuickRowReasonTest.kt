// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.sat.androidRoot
import app.hudcompanion.state.GlassesSettingsGate
import app.hudcompanion.state.GlassesState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.413b, the reasons of the Home quick row (UX-APP-123, `10-phone-screens.md` 7.2): the priority table (in the
 * case, then not connected, then the closed glasses-settings gate), which controls each reason leaves enabled, and the
 * English texts behind the keys. The expected table is written out here, not derived from the function.
 */
class QuickRowReasonTest {
    private val inCase = setOf(GlassesState.G5C_IN_CASE, GlassesState.G5D_CHARGING_IN_CASE)
    private val connected = setOf(GlassesState.G5_CONNECTED, GlassesState.G5L_LOW_BATTERY)
    private val notConnected = GlassesState.entries.toSet() - inCase - connected

    @Test
    fun `reason one - in the case wins over everything, with the gate closed or open`() {
        for (state in inCase) {
            for (gate in listOf(false, true)) {
                assertEquals(QuickReason.IN_CASE, quickRowReason(state, gate), "$state gate=$gate")
            }
        }
    }

    @Test
    fun `reason two - every state that is not connected reads not connected, also with the gate closed`() {
        assertEquals(
            setOf("G0", "G1", "G2", "G3", "G4", "G6", "G7", "G8", "G9"),
            notConnected.map { it.id }.toSet(),
        )
        for (state in notConnected) {
            for (gate in listOf(false, true)) {
                assertEquals(QuickReason.NOT_CONNECTED, quickRowReason(state, gate), "$state gate=$gate")
            }
        }
    }

    @Test
    fun `reason three - connected with the gate closed needs a glasses check, with it open there is no reason`() {
        for (state in connected) {
            assertEquals(QuickReason.NEEDS_CHECK, quickRowReason(state, gateOpen = false), "$state")
            assertNull(quickRowReason(state, gateOpen = true), "$state")
        }
    }

    @Test
    fun `no reason leaves all three on, the gate leaves only Silent mode on, the other two reasons leave none`() {
        assertEquals(QuickEnabled(brightness = true, silent = true, position = true), quickEnabled(null))
        assertEquals(
            QuickEnabled(brightness = false, silent = true, position = false),
            quickEnabled(QuickReason.NEEDS_CHECK),
        )
        for (reason in listOf(QuickReason.IN_CASE, QuickReason.NOT_CONNECTED)) {
            assertEquals(QuickEnabled(false, silent = false, position = false), quickEnabled(reason), "$reason")
        }
    }

    @Test
    fun `today's gate is open, so a connected pair of glasses enables all three tiles`() {
        val state = GlassesState.G5_CONNECTED
        assertEquals(null, quickRowReason(state, GlassesSettingsGate.open()))
    }

    @Test
    fun `the English words behind the keys`() {
        val xml = File(androidRoot, "app/src/main/res/values/strings_quickrow.xml").readText()
        val want =
            mapOf(
                "app_quick_state_off" to "Off",
                "app_quick_state_on" to "On",
                "app_quick_silent" to "Silent mode",
                "app_quick_position" to "Screen position",
                "app_quick_position_short" to "Position",
                "app_quick_brightness_value" to "%1\$d %%",
                "app_quick_brightness_state" to "%1\$d percent",
            )
        for ((key, text) in want) {
            val found = Regex("<string name=\"$key\">([^<]*)</string>").find(xml)?.groupValues?.get(1)
            assertEquals(text, found, key)
        }
    }

    @Test
    fun `T1_263b r2 - the quick row has no reason line any more - its keys are gone, the reason only disables`() {
        val xml = File(androidRoot, "app/src/main/res/values/strings_quickrow.xml").readText()
        assertFalse("app_quick_disabled_" in xml, "no reason key left in strings_quickrow.xml")
        val row = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/home/QuickRow.kt").readText()
        listOf("reasonView", "reasonRow", "QuickIcons.info", "getString(").forEach { word ->
            assertFalse(word in row, "QuickRow draws no reason text: $word")
        }
    }
}
