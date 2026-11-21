// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.content.res.Configuration
import android.view.ViewGroup
import android.widget.LinearLayout
import app.hudcompanion.R
import app.hudcompanion.conformance.Box
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Finding
import app.hudcompanion.conformance.GeometryRules
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.kit.all
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.ui.ShellRig.Companion.halfRowAllowed
import app.hudcompanion.ui.ShellRig.Companion.isEndMargin
import app.hudcompanion.ui.pages.HomeFacts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * T1.383a r2 DoD-UI: every specced state of the Home glasses tile (PS-21 rounds 7-8) on the emulator, in the light
 * and the dark theme, at 412 x 915 and at 360 x 640 with font 200 %: the state word and the DRAWN battery lines read
 * from the tile's views (review I7), each with its colour (low = `critical`, otherwise `on_surface`; no "low" word),
 * C only in the case, NO notice or reason line anywhere on Home (T1.263b r2, [homeNotices]: a state the user must
 * act on - Bluetooth off, Not allowed, Could not connect - is the tile's one state line), and the T1.380 rules (48 dp
 * targets, 8 dp gaps, 16 dp margins - the end margin of the half-row
 * tile excepted, see [ShellRig.homeUnallowed] and [ShellRig.halfRowAllowed] - nothing off screen or cut) with
 * one screenshot each (`T1380SHOT t1383a-<state>-<theme>-<viewport>` lines in logcat). Every state is inspected
 * before the test fails.
 */
class HomeStatesInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val harness = ScreenConformance()
    private val nightBefore = display.shell("cmd uimode night").trim()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @After
    fun backToTheNightModeOfBefore() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    /** One state: the facts, the tile's ONE state line and its battery lines (key, number, low). */
    private class State(
        val name: String,
        val facts: HomeFacts,
        val word: Int,
        val lines: List<Triple<Int, Int, Boolean>> = emptyList(),
    )

    /** The state line, then the drawn battery lines with their colour. */
    private fun shown(activity: ShellActivity): List<String> =
        rig.onMain {
            val tile = checkNotNull(activity.home).tile
            val style = KitStyle(activity)
            listOf(tile.stateView.text.toString()) +
                tile.lineViews.map { "${it.text}/${it.currentTextColor == style.critical}" }
        }

    private fun expected(state: State): List<String> =
        listOf(rig.target.getString(state.word)) +
            state.lines.map { (key, percent, low) -> "${rig.target.getString(key, percent)}/$low" }

    /** With no battery line TalkBack hears exactly the title and the state line (an act-on state included). */
    private fun spoken(
        activity: ShellActivity,
        state: State,
    ): String? {
        if (state.lines.isNotEmpty()) return null
        val heard = rig.onMain { checkNotNull(activity.home).tile.contentDescription.toString() }
        val separator = rig.target.getString(R.string.app_home_spoken_separator)
        val want = listOf(R.string.app_home_glasses, state.word).joinToString(separator) { rig.target.getString(it) }
        return if (heard == want) null else "spoken '$heard', wanted '$want'"
    }

    /** T1.263b r2: no notice line on Home in any state ([homeNotices]). */
    private fun notices(activity: ShellActivity): String? =
        rig.onMain { homeNotices(checkNotNull(activity.home)) }.takeIf { it.isNotEmpty() }?.let { "notices $it" }

    private fun everyState(
        viewport: Viewport,
        dark: Boolean,
    ) {
        display.shell("cmd uimode night ${if (dark) "yes" else "no"}")
        Thread.sleep(NIGHT_MS)
        val activity = rig.show(viewport)
        val night = rig.onMain { activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK }
        assertEquals("the shell is in the dark theme: $dark", dark, night == Configuration.UI_MODE_NIGHT_YES)
        val theme = if (dark) "dark" else "light"
        val found =
            STATES.map { state ->
                rig.onMain { checkNotNull(activity.home).render(state.facts) }
                rig.settle()
                val words = shown(activity)
                val report = harness.inspect(activity, "t1383a-${state.name}-$theme", viewport, logcat = true)
                val wrongWords = if (words == expected(state)) null else "words $words"
                val wrong = listOfNotNull(wrongWords, spoken(activity, state), notices(activity))
                report.label to (rig.homeUnallowed(activity, report, viewport).map(Finding::toString) + wrong)
            }
        assertEquals(found.toString(), emptyList<String>(), found.flatMap { it.second })
    }

    /**
     * Planted negative on the device: a tile that runs over the end margin (390 dp wide in the 380 dp content row at
     * 412) keeps the end-margin finding after [ShellRig.halfRowAllowed]; the exemption only holds a tile that ends at
     * the half.
     */
    @Test
    fun aTileOverTheEndMarginStillFails() {
        display.shell("cmd uimode night no")
        Thread.sleep(NIGHT_MS)
        val viewport = Viewport.REFERENCE
        val activity = rig.show(viewport)
        rig.onMain {
            val home = checkNotNull(activity.home)
            home.render(STATES.first().facts)
            home.tile.layoutParams = LinearLayout.LayoutParams(KitStyle(activity).px(OVER_DP), WRAP)
        }
        rig.settle()
        val report = harness.inspect(activity, "t1383a-planted-over-end", viewport)
        val kept = rig.homeUnallowed(activity, report, viewport)
        assertTrue("the over-wide tile keeps its end-margin finding: $kept", kept.any(::isEndMargin))
    }

    /**
     * Planted negatives of the T1.264b merge (a kit card row on Home; the To-do list is a plugin tile since
     * 2026-11-15): the card is held to the 16 dp end
     * margin ([ShellRig.homeUnallowed] measures Home's cards), and a card row WITHOUT a chevron is a notice line while
     * the chevron row is not ([homeNotices]).
     */
    @Test
    fun aCardOverTheMarginAndARowWithoutChevronStillFail() {
        display.shell("cmd uimode night no")
        Thread.sleep(NIGHT_MS)
        val viewport = Viewport.REFERENCE
        val activity = rig.show(viewport)
        val notices =
            rig.onMain {
                val home = checkNotNull(activity.home)
                home.render(STATES.last().facts)
                val before = homeNotices(home)
                val style = KitStyle(activity)
                val planted = Card(activity, style).also { it.addRow(ListRow(activity, style, RowContent(PLANTED))) }
                (home.tile.parent.parent as ViewGroup).addView(planted)
                val after = homeNotices(home)
                val todoCard = home.frame.all<Card>()[0]
                todoCard.translationX = style.px(SHIFT_DP).toFloat()
                before to after
            }
        assertEquals("the To-do row is not a notice", emptyList<String>(), notices.first)
        assertEquals("a row without a chevron is a notice", listOf(PLANTED), notices.second)
        rig.settle()
        val report = harness.inspect(activity, "t1264b-planted-card-over-end", viewport)
        val kept = rig.homeUnallowed(activity, report, viewport)
        assertTrue("the shifted card keeps its end-margin finding: $kept", kept.any(::isEndMargin))
    }

    /** The pure rule: a tile at the half passes; a box beyond it or a tile past the half keeps the finding. */
    @Test
    fun theHalfRowExemptionHoldsOnlyATileThatEndsAtTheHalf() {
        val w = Viewport.REFERENCE.widthDp.toFloat() // 412: content 380, half (380 - 8) / 2 = 186, tile 16..202
        val tile = Box("tile", 16f, 400f, 202f, 489f, Box.Kind.TARGET)
        val inner = Box("state", 28f, 412f, 150f, 432f, Box.Kind.TEXT)
        val findings = { boxes: List<Box> -> GeometryRules.check(boxes, w, Viewport.REFERENCE.heightDp.toFloat()) }
        val half = listOf(tile, inner)
        assertEquals(listOf<Finding>(), halfRowAllowed(findings(half), half, tile, w).filter(::isEndMargin))
        val banner = Box("banner", 16f, 100f, 405f, 172f, Box.Kind.TARGET) // 7 dp from the end: over the margin
        val withBanner = half + banner
        assertTrue(halfRowAllowed(findings(withBanner), withBanner, tile, w).any(::isEndMargin))
        val wide = tile.copy(right = 300f)
        val wideBoxes = listOf(wide, inner)
        assertTrue(halfRowAllowed(findings(wideBoxes), wideBoxes, wide, w).any(::isEndMargin))
        val over = tile.copy(right = 406f)
        val overBoxes = listOf(over, inner)
        assertTrue(halfRowAllowed(findings(overBoxes), overBoxes, over, w).any(::isEndMargin))
    }

    @Test
    fun everyStateAt412x915Light() = everyState(Viewport.REFERENCE, dark = false)

    @Test
    fun everyStateAt412x915Dark() = everyState(Viewport.REFERENCE, dark = true)

    @Test
    fun everyStateAt360x640Font200Light() = everyState(Viewport.SMALL_200, dark = false)

    @Test
    fun everyStateAt360x640Font200Dark() = everyState(Viewport.SMALL_200, dark = true)

    private companion object {
        const val NIGHT_MS = 2_000L
        const val OVER_DP = 390
        const val SHIFT_DP = 12
        const val PLANTED = "planted notice row"
        const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

        val G = R.string.app_home_battery_g2
        val C = R.string.app_glasses_battery_case
        val R1 = R.string.app_glasses_battery_ring
        val NOT_ALLOWED = R.string.app_glasses_reason_no_permission_short
        private val LOW = BatteryPill.Level(12, low = true, charging = false)
        private val CHARGING = BatteryPill.Level(41, low = false, charging = true)

        private fun facts(
            glasses: GlassesState,
            battery: BatteryPill = BatteryPill.None,
            case: Int? = null,
            ring: Int? = null,
        ) = HomeFacts(LinkRowState.UP, null, glasses, battery, case, ring)

        val STATES =
            listOf(
                State(
                    "connected",
                    facts(GlassesState.G5_CONNECTED, BatteryPill.Level(87, false, false), case = 24, ring = 36),
                    R.string.app_home_glasses_connected,
                    listOf(Triple(G, 87, false), Triple(R1, 36, false)),
                ),
                State(
                    "low",
                    facts(GlassesState.G5L_LOW_BATTERY, LOW, ring = 9),
                    R.string.app_home_glasses_connected,
                    listOf(Triple(G, 12, true), Triple(R1, 9, true)),
                ),
                State(
                    "charging-in-case",
                    facts(GlassesState.G5D_CHARGING_IN_CASE, CHARGING, case = 24),
                    R.string.app_home_glasses_charging_in_case,
                    listOf(Triple(G, 41, false), Triple(C, 24, false)),
                ),
                State("connecting", facts(GlassesState.G4_CONNECTING), R.string.app_home_glasses_connecting),
                State("elsewhere", facts(GlassesState.G6_AWAY, LOW), R.string.app_home_glasses_disconnected),
                State("idle", facts(GlassesState.G9_PAIRED_IDLE), R.string.app_home_glasses_disconnected),
                State("in-case", facts(GlassesState.G5C_IN_CASE), R.string.app_home_glasses_in_case),
                State("bt-off", facts(GlassesState.G3_BLUETOOTH_OFF), R.string.app_glasses_reason_bt_off_short),
                State("no-permission", facts(GlassesState.G2_NO_PERMISSION), NOT_ALLOWED),
                State("error", facts(GlassesState.G8_ERROR), R.string.app_glasses_reason_error_short),
                State("save-failed", facts(GlassesState.G7_SAVE_FAILED), R.string.app_glasses_reason_error_short),
                State("no-glasses", facts(GlassesState.G0_NOT_PAIRED), R.string.app_home_glasses_none),
            )
    }
}
