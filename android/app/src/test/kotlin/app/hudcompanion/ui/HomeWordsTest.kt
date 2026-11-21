// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import app.hudcompanion.R
import app.hudcompanion.sat.androidRoot
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.ui.pages.BatteryLine
import app.hudcompanion.ui.pages.HomeFacts
import app.hudcompanion.ui.pages.TileWords
import app.hudcompanion.ui.pages.glassesTile
import app.hudcompanion.ui.pages.linkWordOf
import app.hudcompanion.ui.pages.lowMarkAfter
import app.hudcompanion.ui.pages.previewOn
import app.hudcompanion.ui.pages.previewShown
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.383a r2, the words of Home (PS-21, `10-phone-screens.md` section 7 rounds 6-8; `21-flows-device.md` section 3):
 * the glasses tile per derived state, its battery TEXT lines G / C / R (low = colour only, the same key and spoken
 * text; C only in the case), the preview shown and on, the low mark over an unknown reading (review I4), the English
 * texts behind the keys (UX-APP-110) and the debug-only Settings entry (review B2: in debug, absent in release).
 */
class HomeWordsTest {
    private fun facts(
        glasses: GlassesState = GlassesState.G5_CONNECTED,
        battery: BatteryPill = BatteryPill.None,
        case: Int? = null,
        ring: Int? = null,
    ) = HomeFacts(LinkRowState.UP, null, glasses, battery, case, ring)

    private fun nameOf(id: Int): String =
        R.string::class.java.fields
            .single { it.getInt(null) == id }
            .name

    private val g87 = BatteryPill.Level(87, low = false, charging = false)
    private val gLine = BatteryLine(R.string.app_home_battery_g2, R.string.app_home_battery_g2_spoken, 87, false)

    @Test
    fun `every Hermes row keeps the word its LinkRowState names (PS-41 and the banners)`() {
        LinkRowState.entries.forEach { row -> assertEquals(row.word, nameOf(linkWordOf(row)), "$row") }
    }

    @Test
    fun `the tile's state line per derived state, as 21-flows-device section 3`() {
        val table =
            mapOf(
                GlassesState.G0_NOT_PAIRED to R.string.app_home_glasses_none,
                GlassesState.G1_LINK_OFF to R.string.app_home_glasses_disconnected,
                GlassesState.G2_NO_PERMISSION to R.string.app_glasses_reason_no_permission_short,
                GlassesState.G3_BLUETOOTH_OFF to R.string.app_glasses_reason_bt_off_short,
                GlassesState.G4_CONNECTING to R.string.app_home_glasses_connecting,
                GlassesState.G5_CONNECTED to R.string.app_home_glasses_connected,
                GlassesState.G5C_IN_CASE to R.string.app_home_glasses_in_case,
                GlassesState.G5D_CHARGING_IN_CASE to R.string.app_home_glasses_charging_in_case,
                GlassesState.G5L_LOW_BATTERY to R.string.app_home_glasses_connected,
                GlassesState.G6_AWAY to R.string.app_home_glasses_disconnected,
                GlassesState.G7_SAVE_FAILED to R.string.app_glasses_reason_error_short,
                GlassesState.G8_ERROR to R.string.app_glasses_reason_error_short,
                GlassesState.G9_PAIRED_IDLE to R.string.app_home_glasses_disconnected,
            )
        assertEquals(GlassesState.entries.toSet(), table.keys)
        table.forEach { (state, word) -> assertEquals(word, glassesTile(facts(glasses = state)).state, "$state") }
    }

    @Test
    fun `T1_263b r2 - no reason line, a state the user must act on names itself in the one state line`() {
        val actOn =
            mapOf(
                GlassesState.G2_NO_PERMISSION to "Not allowed",
                GlassesState.G3_BLUETOOTH_OFF to "Bluetooth off",
                GlassesState.G7_SAVE_FAILED to "Could not connect",
                GlassesState.G8_ERROR to "Could not connect",
            )
        val xml = File(androidRoot, "app/src/main/res/values/strings_home.xml").readText()
        actOn.forEach { (state, english) ->
            val key = nameOf(glassesTile(facts(glasses = state)).state)
            assertTrue(Regex("name=\"$key\">$english<").containsMatchIn(xml), "$state: the tile reads $english")
        }
        val fields =
            TileWords::class.java.declaredFields
                .map { it.name }
                .filterNot { it.startsWith("$") }
        assertEquals(listOf("state", "lines"), fields, "the tile words hold one state line and the battery lines")
    }

    @Test
    fun `G 87 percent while connected with a level, no line while unknown or away`() {
        assertEquals(listOf(gLine), glassesTile(facts(battery = g87)).lines)
        assertEquals(emptyList<BatteryLine>(), glassesTile(facts()).lines, "unknown level: no line, never a dash")
        GlassesState.entries.filterNot { it.isConnected }.forEach { away ->
            assertEquals(emptyList<BatteryLine>(), glassesTile(facts(away, g87)).lines, "$away: no G while away")
        }
    }

    @Test
    fun `low is colour only - the same key and the same spoken key, only the low flag differs`() {
        val low = BatteryPill.Level(12, low = true, charging = false)
        val line = glassesTile(facts(GlassesState.G5L_LOW_BATTERY, low)).lines.single()
        assertEquals(BatteryLine(R.string.app_home_battery_g2, R.string.app_home_battery_g2_spoken, 12, true), line)
        val ring = glassesTile(facts(ring = 15)).lines.single()
        val ringKeys = R.string.app_glasses_battery_ring to R.string.app_glasses_battery_ring_spoken
        assertEquals(ringKeys, ring.text to ring.spoken)
        assertTrue(ring.low, "15 % is low")
        assertFalse(glassesTile(facts(ring = 16)).lines.single().low, "16 % is not low")
    }

    @Test
    fun `C only while the glasses are in the case, in the order G C R out of it`() {
        val charging = BatteryPill.Level(41, low = false, charging = true)
        val inCase = glassesTile(facts(GlassesState.G5D_CHARGING_IN_CASE, charging, case = 24)).lines
        assertEquals(listOf(R.string.app_home_battery_g2, R.string.app_glasses_battery_case), inCase.map { it.text })
        assertEquals(listOf(41, 24), inCase.map { it.percent })
        val out = glassesTile(facts(GlassesState.G5_CONNECTED, g87, case = 24, ring = 36)).lines
        assertEquals(listOf(gLine), out.take(1), "out of the case: C hidden even with a known case level")
        assertEquals(
            listOf(R.string.app_home_battery_g2, R.string.app_glasses_battery_ring),
            out.map { it.text },
            "out of the case: G then R",
        )
        assertEquals(1, glassesTile(facts(GlassesState.G5C_IN_CASE, case = 9)).lines.size)
    }

    @Test
    fun `F4 - in the case the battery text is G and C only, never R (mockup D)`() {
        val charging = BatteryPill.Level(41, low = false, charging = true)
        val ringKey = R.string.app_glasses_battery_ring
        listOf(GlassesState.G5C_IN_CASE, GlassesState.G5D_CHARGING_IN_CASE).forEach { state ->
            val lines = glassesTile(facts(state, charging, case = 24, ring = 36)).lines
            assertEquals(listOf(41, 24), lines.map { it.percent }, "$state: G 41 and C 24")
            assertFalse(lines.any { it.text == ringKey }, "$state: no R line in the case")
            assertEquals(
                emptyList<BatteryLine>(),
                glassesTile(facts(state, ring = 9)).lines,
                "$state: a ring level alone shows nothing in the case",
            )
        }
        GlassesState.entries.filterNot { it.isInCase }.forEach { state ->
            val ring = glassesTile(facts(state, ring = 36)).lines.singleOrNull { it.text == ringKey }
            assertEquals(36, ring?.percent, "$state: R stays while the glasses are not in the case")
        }
    }

    @Test
    fun `the preview is hidden in G0 and on only in G5 and G5L`() {
        assertFalse(previewShown(GlassesState.G0_NOT_PAIRED))
        GlassesState.entries.filterNot { it == GlassesState.G0_NOT_PAIRED }.forEach { assertTrue(previewShown(it)) }
        val on = GlassesState.entries.filter(::previewOn).toSet()
        assertEquals(setOf(GlassesState.G5_CONNECTED, GlassesState.G5L_LOW_BATTERY), on)
    }

    @Test
    fun `an unknown reading keeps the low mark, a known level sets it (review I4)`() {
        assertTrue(lowMarkAfter(true, BatteryPill.None))
        assertFalse(lowMarkAfter(false, BatteryPill.None))
        assertFalse(lowMarkAfter(true, g87))
        assertTrue(lowMarkAfter(false, BatteryPill.Level(12, low = true, charging = false)))
    }

    @Test
    fun `the English texts of the Home keys - no low word, no enum name, no code`() {
        val texts = strings("app/src/main/res/values/strings_home.xml")
        assertEquals("G %1\$d %%", texts["app_home_battery_g2"])
        assertEquals("C %1\$d %%", texts["app_glasses_battery_case"])
        assertEquals("R %1\$d %%", texts["app_glasses_battery_ring"])
        assertEquals("G %1\$d percent", texts["app_home_battery_g2_spoken"])
        assertEquals("Glasses screen, off", texts["app_home_preview_off"])
        assertEquals("Not connected", texts["app_home_glasses_disconnected"])
        assertEquals("Bluetooth off", texts["app_glasses_reason_bt_off_short"])
        assertEquals("Not allowed", texts["app_glasses_reason_no_permission_short"])
        assertEquals("Could not connect", texts["app_glasses_reason_error_short"])
        listOf("bt_off", "no_permission", "error").forEach {
            assertFalse(texts.containsKey("app_home_glasses_$it"), "review S1: the state word stays ($it)")
        }
        assertFalse(texts.keys.any { it.endsWith("_low") }, "round 8: the _low keys are dropped")
        val lowWord = Regex("\\blow\\b")
        assertFalse(texts.values.any { lowWord.containsMatchIn(it.lowercase()) }, "round 8: no low word anywhere")
        assertFalse(texts.containsKey("app_home_hermes"), "round 6: no Hermes tile on Home")
        // GS-4: `app_home_copy_*` repeat the firmware's own words on its screen (R15 "Even AI Listening"), not ours.
        val ours = texts.filterKeys { "battery" !in it && "preview" !in it && "separator" !in it && "_copy_" !in it }
        ours.forEach { (key, text) ->
            assertTrue(Regex("[A-Z][a-z…]*( [a-z…]+)*").matches(text), "$key: $text is not plain words")
        }
    }

    @Test
    fun `the Settings debug entry is in the debug source set only, the release twin opens nothing (review B2)`() {
        val debug = File(androidRoot, "app/src/debug/kotlin/app/hudcompanion/ui/DeveloperTools.kt").readText()
        listOf("LinkSettingsActivity", "AboutActivity").forEach { screen ->
            assertTrue("$screen::class.java" in debug, "debug entry does not open $screen")
        }
        assertFalse("PrototypeActivity" in debug.replace(Regex("(?s)/\\*.*?\\*/"), ""), "the Prototype row is gone")
        val release = File(androidRoot, "app/src/release/kotlin/app/hudcompanion/ui/DeveloperTools.kt").readText()
        assertFalse(Regex("Activity|Intent|R\\.string").containsMatchIn(release), "release twin adds something")
        assertTrue(File(androidRoot, "app/src/debug/res/values/strings_settings_debug.xml").isFile)
        val elsewhere = listOf("main", "release").map { File(androidRoot, "app/src/$it/res") }
        elsewhere.forEach { res ->
            val leaks = res.walk().filter { it.isFile && "app_settings_debug_" in it.readText() }.toList()
            assertEquals(emptyList<File>(), leaks, "debug entry strings outside src/debug")
        }
    }

    private fun strings(path: String): Map<String, String> {
        val xml = File(androidRoot, path).readText()
        return Regex("""<string name="([a-z0-9_]+)">([^<]*)</string>""")
            .findAll(xml)
            .associate { it.groupValues[1] to it.groupValues[2] }
    }
}
