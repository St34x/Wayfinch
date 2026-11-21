// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.R
import app.hudcompanion.sat.androidRoot
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.ui.pages.HomeFacts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.412 part s, the mirror card model (`10-phone-screens.md` section 7.2 with the round-3 state table, rounds 6-8;
 * CODE-DIFF 47): every derived state G0..G9 with G5c / G5d / G5L gives its panel, chip, ONE state line (an act-on
 * state names itself there, T1.263b r2) and battery text exactly as the table; no dash anywhere; Silent mode
 * (`paused`) only sets the panel of a connected, out-of-the-case display; the TalkBack words follow the colour rule of
 * the copy (GS-4: on only while green).
 */
class MirrorCardModelTest {
    private val offline = R.string.app_home_mirror_offline
    private val none = R.string.app_home_glasses_disconnected
    private val g87 = BatteryPill.Level(87, low = false, charging = false)

    private data class Row(
        val panel: MirrorPanel,
        val chip: Int?,
        val state: Int,
        val description: Int? = R.string.app_home_preview_off,
    )

    private fun facts(
        glasses: GlassesState,
        battery: BatteryPill = BatteryPill.None,
        case: Int? = null,
        ring: Int? = null,
    ) = HomeFacts(LinkRowState.UP, null, glasses, battery, case, ring)

    private val table: Map<GlassesState, Row> =
        mapOf(
            GlassesState.G0_NOT_PAIRED to Row(MirrorPanel.HIDDEN, null, R.string.app_home_glasses_none, null),
            GlassesState.G1_LINK_OFF to Row(MirrorPanel.OFFLINE, offline, none),
            GlassesState.G2_NO_PERMISSION to
                Row(MirrorPanel.OFFLINE, offline, R.string.app_glasses_reason_no_permission_short),
            GlassesState.G3_BLUETOOTH_OFF to
                Row(MirrorPanel.OFFLINE, offline, R.string.app_glasses_reason_bt_off_short),
            GlassesState.G4_CONNECTING to Row(MirrorPanel.OFFLINE, offline, R.string.app_home_glasses_connecting),
            GlassesState.G5_CONNECTED to
                Row(MirrorPanel.LIVE, R.string.app_home_mirror_live, R.string.app_home_glasses_connected),
            GlassesState.G5C_IN_CASE to
                Row(
                    MirrorPanel.IN_CASE,
                    R.string.app_home_mirror_in_case,
                    R.string.app_home_glasses_in_case,
                    description = inCase(),
                ),
            GlassesState.G5D_CHARGING_IN_CASE to
                Row(
                    MirrorPanel.IN_CASE,
                    R.string.app_home_mirror_charging,
                    R.string.app_home_glasses_charging_in_case,
                    description = inCase(),
                ),
            GlassesState.G5L_LOW_BATTERY to
                Row(MirrorPanel.LIVE, R.string.app_home_mirror_live, R.string.app_home_glasses_connected),
            GlassesState.G6_AWAY to Row(MirrorPanel.OFFLINE, offline, none),
            GlassesState.G7_SAVE_FAILED to
                Row(MirrorPanel.OFFLINE, offline, R.string.app_glasses_reason_error_short),
            GlassesState.G8_ERROR to Row(MirrorPanel.OFFLINE, offline, R.string.app_glasses_reason_error_short),
            GlassesState.G9_PAIRED_IDLE to Row(MirrorPanel.OFFLINE, offline, none),
        )

    private fun on() = R.string.app_home_preview_on

    private fun inCase() = R.string.app_home_preview_in_case

    @Test
    fun `the table covers every state and each row is exactly the card of its state`() {
        assertEquals(GlassesState.entries.toSet(), table.keys)
        table.forEach { (state, row) ->
            val card = mirrorCard(facts(state))
            assertEquals(row.panel, card.panel, "$state: panel")
            assertEquals(row.chip, card.chip, "$state: chip")
            assertEquals(row.state, card.state, "$state: state line")
            assertEquals(row.description, card.description, "$state: TalkBack description")
        }
    }

    @Test
    fun `GS-4 - TalkBack says on only while the copy is green, in the case always in the case`() {
        GlassesState.entries.forEach { state ->
            val green = mirrorCard(facts(state), green = true).description
            val grey = mirrorCard(facts(state)).description
            when {
                state == GlassesState.G0_NOT_PAIRED -> assertEquals(listOf(null, null), listOf(green, grey), "G0")
                state.isInCase -> assertEquals(listOf(inCase(), inCase()), listOf(green, grey), "$state")
                else -> assertEquals(listOf(on(), R.string.app_home_preview_off), listOf(green, grey), "$state")
            }
        }
    }

    @Test
    fun `battery text per state is G then C then R and never a dash`() {
        val charging = BatteryPill.Level(41, low = false, charging = true)
        val g = R.string.app_home_battery_g2
        val c = R.string.app_glasses_battery_case
        val r = R.string.app_glasses_battery_ring
        assertEquals(listOf(g), mirrorCard(facts(GlassesState.G5_CONNECTED, g87, case = 24)).lines.map { it.text })
        assertEquals(listOf(g, r), mirrorCard(facts(GlassesState.G5_CONNECTED, g87, ring = 36)).lines.map { it.text })
        val inCase = mirrorCard(facts(GlassesState.G5D_CHARGING_IN_CASE, charging, case = 24))
        assertEquals(listOf(g, c), inCase.lines.map { it.text })
        assertEquals(emptyList<Int>(), mirrorCard(facts(GlassesState.G5_CONNECTED)).lines.map { it.text })
        GlassesState.entries.forEach { state ->
            val lines = mirrorCard(facts(state, g87, case = 24, ring = 36)).lines
            assertTrue(lines.all { it.percent in 0..100 }, "$state: a line is a number, never a placeholder")
        }
    }

    @Test
    fun `F4 - in the case the battery text is G and C only, never R`() {
        val charging = BatteryPill.Level(41, low = false, charging = true)
        listOf(GlassesState.G5C_IN_CASE, GlassesState.G5D_CHARGING_IN_CASE).forEach { state ->
            val lines = mirrorCard(facts(state, charging, case = 24, ring = 36)).lines
            assertEquals(listOf(41, 24), lines.map { it.percent }, "$state: G 41 and C 24 only")
            assertFalse(lines.any { it.text == R.string.app_glasses_battery_ring }, "$state: R is hidden in the case")
        }
    }

    @Test
    fun `the in-case panel is the in-case panel for both case states, with or without levels`() {
        listOf(GlassesState.G5C_IN_CASE, GlassesState.G5D_CHARGING_IN_CASE).forEach { state ->
            assertEquals(MirrorPanel.IN_CASE, mirrorCard(facts(state, g87, case = 24)).panel)
            val paused = mirrorCard(facts(state), paused = true).panel
            assertEquals(MirrorPanel.IN_CASE, paused, "$state: paused is ignored")
        }
    }

    @Test
    fun `Silent mode paused dims only a connected display out of the case`() {
        val paused = GlassesState.entries.associateWith { mirrorCard(facts(it), paused = true) }
        val live = GlassesState.entries.associateWith { mirrorCard(facts(it)) }
        listOf(GlassesState.G5_CONNECTED, GlassesState.G5L_LOW_BATTERY).forEach { state ->
            assertEquals(MirrorPanel.PAUSED, paused.getValue(state).panel, "$state")
            assertEquals(R.string.app_home_mirror_paused, paused.getValue(state).chip, "$state: chip Paused")
            assertEquals(R.string.app_home_preview_off, paused.getValue(state).description, "$state: reads off")
        }
        GlassesState.entries.filterNot { it.isConnected && !it.isInCase }.forEach { state ->
            assertEquals(live.getValue(state), paused.getValue(state), "$state: paused changes nothing")
        }
        assertEquals(MirrorPanel.LIVE, live.getValue(GlassesState.G5_CONNECTED).panel, "paused is false until bound")
    }

    @Test
    fun `the mirror keys read as the table says and no Home string holds a dash`() {
        val texts = strings("app/src/main/res/values/strings_home.xml")
        assertEquals("Live", texts["app_home_mirror_live"])
        assertEquals("Paused", texts["app_home_mirror_paused"])
        assertEquals("In case", texts["app_home_mirror_in_case"])
        assertEquals("Charging", texts["app_home_mirror_charging"])
        assertEquals("Not connected", texts["app_home_mirror_offline"])
        assertEquals("Glasses screen, off, glasses in the case", texts["app_home_preview_in_case"])
        assertFalse(texts.values.any { "—" in it || it.trim() == "-" }, "never a dash for a missing value")
    }

    private fun strings(path: String): Map<String, String> =
        Regex("""<string name="([a-z0-9_]+)">([^<]*)</string>""")
            .findAll(File(androidRoot, path).readText())
            .associate { it.groupValues[1] to it.groupValues[2] }
}
