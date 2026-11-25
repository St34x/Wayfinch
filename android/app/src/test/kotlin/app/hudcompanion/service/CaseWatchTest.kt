// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.R
import app.hudcompanion.glasses.port.CaseInfo
import app.hudcompanion.glasses.port.FakeGlasses
import app.hudcompanion.glasses.port.GestureKind
import app.hudcompanion.glasses.port.GlassesEvent
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.home.IdleScreen
import app.hudcompanion.sat.androidRoot
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesFacts
import app.hudcompanion.state.GlassesMirrorHolder
import app.hudcompanion.state.GlassesMirrorInput
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.state.batteryPill
import app.hudcompanion.state.deriveGlassesState
import app.hudcompanion.ui.pages.HomeFacts
import app.hudcompanion.ui.pages.glassesTile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The glasses in the charging case: the case facts from the port's events ([CaseWatch]), the notification's In case
 * words ([caseText], texts from the resource file), the glasses state's facts ([withCase]) and the case's own charge
 * `C` (the level of the last caseInfo push) on the Home glasses tile and in the In case words, none out of the case
 * and none without a level.
 */
class CaseWatchTest {
    private val strings = File(androidRoot, "app/src/main/res/values/strings_link.xml").readText()

    private fun resource(name: String) =
        Regex("""<string name="$name">([^<]*)</string>""")
            .find(strings)
            .let { checkNotNull(it) { "no string $name" } }
            .groupValues[1]
            .replace("%%", "%")

    /** The formats exactly as the resource file has them (the placeholders filled the way `getString` does). */
    private val formats =
        CaseFormats(
            { resource("app_link_glasses_in_case_charging_level").replace("%1\$d", it.toString()) },
            { resource("app_link_glasses_in_case_level").replace("%1\$d", it.toString()) },
            resource("app_link_glasses_in_case_charging"),
            resource("app_link_glasses_in_case"),
            { words, g, c ->
                resource("app_link_glasses_in_case_levels")
                    .replace("%1\$s", words)
                    .replace("%2\$d", g.toString())
                    .replace("%3\$d", c.toString())
            },
            { words, c ->
                resource("app_link_glasses_in_case_case_level").replace("%1\$s", words).replace("%2\$d", c.toString())
            },
        )

    private val connected = GlassesStatus(GlassesWord.CONNECTED)

    private val reports = mutableListOf<Pair<Boolean?, Boolean>>()
    private val inputs = mutableListOf<GlassesMirrorInput>()
    private val watch = CaseWatch({ inCase, charging, _ -> reports += inCase to charging }, inputs::add) { AT_MS }

    private val caseDocked =
        LinkBattery.Reading(connected = true, g2 = 87, glasses = connected, inCase = true, caseLevel = 24)
    private var caseReading = LinkBattery.Reading(connected = true, g2 = 87, glasses = connected)

    private fun caseReport(
        inCase: Boolean?,
        charging: Boolean,
        caseLevel: Int?,
    ) {
        caseReading = caseReading.copy(inCase = inCase, charging = charging, caseLevel = caseLevel)
    }

    private val caseWatch = CaseWatch(::caseReport, {}) { AT_MS }

    private val glassesAndCase = listOf(R.string.app_home_battery_g2 to 87, R.string.app_glasses_battery_case to 24)
    private val glassesOnly = listOf(R.string.app_home_battery_g2 to 87)

    private fun tile(
        state: GlassesState,
        now: LinkBattery.Reading,
    ): List<Pair<Int, Int>> {
        val facts = HomeFacts(LinkRowState.UP, null, state, batteryPill(now.g2, false, false), now.caseLevel)
        return glassesTile(facts).lines.map { it.text to it.percent }
    }

    @Test
    fun `the In case words while docked on a live link`() {
        val docked = LinkBattery.Reading(connected = true, g2 = 80, glasses = connected, inCase = true)
        assertEquals("In case · charging 80%", caseText(formats, docked.copy(charging = true)))
        assertEquals("In case · 100%", caseText(formats, docked.copy(g2 = 100)))
        assertEquals("In case · charging", caseText(formats, docked.copy(g2 = null, charging = true)))
        assertEquals("In case", caseText(formats, docked.copy(g2 = 101)))
    }

    @Test
    fun `out of the case, not known, or no live link, the link words stay`() {
        val docked = LinkBattery.Reading(connected = true, g2 = 80, glasses = connected, inCase = true)
        assertNull(caseText(formats, docked.copy(inCase = false)))
        assertNull(caseText(formats, docked.copy(inCase = null)))
        assertNull(caseText(formats, docked.copy(glasses = null)), "the glasses are not wanted")
        assertNull(caseText(formats, docked.copy(glasses = GlassesStatus(GlassesWord.RECONNECTING, 6))))
        assertNull(caseText(formats, docked.copy(glasses = GlassesStatus(GlassesWord.CONNECTING))))
        assertNull(caseText(formats, docked.copy(glasses = GlassesStatus(GlassesWord.WAITING))))
    }

    @Test
    fun `docking, charging and a link drop reach the reading and the mirror`() {
        watch.onEvent(CaseInfo(caseBattery = 70, charging = false, lidRaw = 1, inCase = true, error = 0))
        watch.onEvent(GlassesEvent.Battery(level = 64, charging = true, device = "g2"))
        watch.onEvent(GlassesEvent.Gesture(GestureKind.TAP, 1)) // nothing of the case
        watch.onEvent(GlassesEvent.LinkDown)
        assertEquals(listOf(true to false, true to true, null to true), reports)
        assertEquals(
            listOf(GlassesMirrorInput.InCase(true, AT_MS), GlassesMirrorInput.Battery(64, true, AT_MS)),
            inputs,
        )
    }

    @Test
    fun `an undock push makes in case false and the mirror follows`() {
        val holder = GlassesMirrorHolder()
        val own = CaseWatch({ _, _, _ -> }, holder::apply) { AT_MS }
        own.onEvent(CaseInfo(70, false, 1, true, 0))
        assertEquals(true, holder.mirror.value.inCase)
        own.onEvent(CaseInfo(70, false, 0, false, 0))
        assertEquals(false, holder.mirror.value.inCase)
    }

    @Test
    fun `the glasses state reads in case and charging from the reading`() {
        val facts =
            GlassesFacts(
                pinStored = true,
                linkWish = true,
                glassesWish = true,
                permissionGranted = true,
                adapterOn = true,
                driver = GlassesTextState.CONNECTED,
            )
        val reading = LinkBattery.Reading(connected = true, glasses = connected)
        assertEquals(GlassesState.G5_CONNECTED, deriveGlassesState(facts.withCase(reading)))
        assertEquals(GlassesState.G5C_IN_CASE, deriveGlassesState(facts.withCase(reading.copy(inCase = true))))
        val charging = facts.withCase(reading.copy(charging = true))
        assertEquals(GlassesState.G5D_CHARGING_IN_CASE, deriveGlassesState(charging))
    }

    @Test
    fun `the Home preview battery and the In case words read the one battery event`() {
        val holder = GlassesMirrorHolder()
        var reading = LinkBattery.Reading(connected = true, glasses = connected)
        val report: (Boolean?, Boolean, Int?) -> Unit = { inCase, charging, _ ->
            reading = reading.copy(inCase = inCase, charging = charging)
        }
        val own = CaseWatch(report, holder::apply) { AT_MS }
        val screen = IdleScreen(FakeGlasses({ AT_MS }), {}, own) { g2, r1 -> reading = reading.copy(g2 = g2, r1 = r1) }
        listOf(
            GlassesEvent.Battery(64, charging = true, device = "g2"),
            CaseInfo(caseBattery = 70, charging = false, lidRaw = 1, inCase = true, error = 0),
            GlassesEvent.Battery(65, charging = true, device = "g2"),
        ).forEach(screen::onEvent)
        // the Home feed's pill: the mirror's level first, the notification reading's level after it
        val pill = batteryPill(holder.mirror.value.battery ?: reading.g2, holder.mirror.value.charging == true, false)
        assertEquals(65, (pill as BatteryPill.Level).percent, "the level the preview's battery bars are drawn from")
        assertEquals(reading.charging, pill.charging)
        assertEquals("In case · charging 65%", caseText(formats, reading), "the same level in the notification")
        screen.onEvent(GlassesEvent.Battery(66, charging = false, device = "g2"))
        val later = batteryPill(holder.mirror.value.battery ?: reading.g2, holder.mirror.value.charging == true, false)
        assertEquals(66, (later as BatteryPill.Level).percent)
        assertEquals("In case · 66%", caseText(formats, reading))
    }

    @Test
    fun `in the case with a case level the notification reads G and C`() {
        assertEquals("In case · G 87% · C 24%", caseText(formats, caseDocked))
        assertEquals("In case · charging · G 87% · C 24%", caseText(formats, caseDocked.copy(charging = true)))
        assertEquals("In case · C 24%", caseText(formats, caseDocked.copy(g2 = null)))
        assertEquals("In case · charging · C 24%", caseText(formats, caseDocked.copy(g2 = null, charging = true)))
    }

    @Test
    fun `a caseInfo push with a level gives the Home tile its C line`() {
        caseWatch.onEvent(CaseInfo(caseBattery = 24, charging = false, lidRaw = 1, inCase = true, error = 0))
        assertEquals(24, caseReading.caseLevel)
        assertEquals(glassesAndCase, tile(GlassesState.G5C_IN_CASE, caseReading))
        assertEquals(glassesAndCase, tile(GlassesState.G5D_CHARGING_IN_CASE, caseReading))
    }

    @Test
    fun `no case level means no C on either surface`() {
        caseWatch.onEvent(CaseInfo(caseBattery = null, charging = false, lidRaw = 1, inCase = true, error = 0))
        assertNull(caseReading.caseLevel)
        assertEquals(glassesOnly, tile(GlassesState.G5C_IN_CASE, caseReading))
        assertEquals("In case · 87%", caseText(formats, caseDocked.copy(caseLevel = null)))
        assertEquals("In case · charging 87%", caseText(formats, caseDocked.copy(caseLevel = null, charging = true)))
        val noCaseWords = CaseFormats({ "c$it" }, { "l$it" }, "c", "i")
        assertEquals("l87", caseText(noCaseWords, caseDocked), "formats without the C words keep the In case words")
    }

    @Test
    fun `a docked case at 0 percent shows C 0 on the Home tile, not the glasses line alone`() {
        caseWatch.onEvent(CaseInfo(caseBattery = 0, charging = false, lidRaw = 1, inCase = true, error = 0))
        assertEquals(0, caseReading.caseLevel)
        val glassesAndEmptyCase = listOf(R.string.app_home_battery_g2 to 87, R.string.app_glasses_battery_case to 0)
        assertEquals(glassesAndEmptyCase, tile(GlassesState.G5C_IN_CASE, caseReading))
        assertEquals("In case · G 87% · C 0%", caseText(formats, caseDocked.copy(caseLevel = 0)))
    }

    @Test
    fun `Home's charging flag is the reported one, the mirror's first, else the link reading's`() {
        val charging = caseDocked.copy(charging = true)
        assertEquals(true, glassesCharging(null, charging), "no mirror flag: the link reading's field 13")
        assertEquals(false, glassesCharging(null, caseDocked))
        assertEquals(true, glassesCharging(true, caseDocked), "the mirror's flag wins when it has one")
        assertEquals(false, glassesCharging(false, charging))
        caseWatch.onEvent(GlassesEvent.Battery(level = 41, charging = true, device = "g2"))
        assertEquals(true, glassesCharging(null, caseReading), "a field-13 push reaches Home through the reading")
    }

    @Test
    fun `out of the case or after a link drop there is no C line`() {
        caseWatch.onEvent(CaseInfo(caseBattery = 24, charging = false, lidRaw = 1, inCase = true, error = 0))
        caseWatch.onEvent(CaseInfo(caseBattery = 24, charging = false, lidRaw = 0, inCase = false, error = 0))
        assertNull(caseReading.caseLevel, "an undock push with a level keeps no C")
        assertEquals(glassesOnly, tile(GlassesState.G5_CONNECTED, caseReading))
        assertEquals(glassesOnly, tile(GlassesState.G5_CONNECTED, caseDocked))
        assertNull(caseText(formats, caseDocked.copy(inCase = false)))
        caseWatch.onEvent(CaseInfo(caseBattery = 30, charging = false, lidRaw = 1, inCase = true, error = 0))
        assertEquals(30, caseReading.caseLevel)
        caseWatch.onEvent(GlassesEvent.LinkDown)
        assertNull(caseReading.caseLevel, "a link drop forgets the case level")
        assertNull(caseReading.inCase)
    }

    @Test
    fun `a glasses battery event keeps the case level`() {
        caseWatch.onEvent(CaseInfo(caseBattery = 24, charging = false, lidRaw = 1, inCase = true, error = 0))
        caseWatch.onEvent(GlassesEvent.Battery(level = 88, charging = true, device = "g2"))
        assertEquals(24, caseReading.caseLevel)
        assertEquals(true, caseReading.charging)
    }

    private companion object {
        const val AT_MS = 1_794_764_433_175L
    }
}
