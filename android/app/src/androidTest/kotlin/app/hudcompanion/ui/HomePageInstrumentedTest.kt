// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.graphics.RectF
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.StatusCard
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.ui.pages.HomeFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import kotlin.math.abs

/**
 * T1.383a r2 DoD-UI on the emulator, the shell's Home tab (PS-21, operator rounds 6-8): no app bar; the preview full
 * width at 576:288 16 from the edges, in the full-width mirror zone (T1.263b r2: 16 around it, the quick row 12 under
 * the zone); ONE glasses tile in the start half, the Brightness-tile size (412: 186 x 89, 360: 160 x 76), 8 below the
 * quick row, full width at font 200 % (review I5); tile -> PS-42 Glasses with one real tap;
 * one spoken label (TalkBack) with the battery read like the text; the tile on the right in RTL; low = the `critical`
 * text colour and the same text; the progress bar only after 2 s of Connecting. One measured number per test.
 */
class HomePageInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    private fun open(
        facts: HomeFacts = LINKED,
        viewport: Viewport = Viewport.REFERENCE,
    ): ShellActivity {
        val activity = rig.show(viewport)
        render(activity, facts)
        return activity
    }

    private fun render(
        activity: ShellActivity,
        facts: HomeFacts,
    ) {
        rig.onMain { checkNotNull(activity.home) { "Home was not built" }.render(facts) }
        rig.settle()
    }

    private fun tile(activity: ShellActivity): StatusCard = rig.onMain { checkNotNull(activity.home).tile }

    private fun preview(activity: ShellActivity): View = rig.onMain { checkNotNull(activity.home).preview }

    /** [view]'s bounds in dp from the window's top-left corner. */
    private fun dp(view: View): RectF =
        rig.onMain {
            val at = IntArray(2).also { view.getLocationInWindow(it) }
            val d = view.resources.displayMetrics.density
            RectF(at[0] / d, at[1] / d, (at[0] + view.width) / d, (at[1] + view.height) / d)
        }

    private fun near(
        what: String,
        want: Float,
        got: Float,
    ) = assertTrue("$what: $got dp, want $want", abs(want - got) <= SLACK_DP)

    @Test
    fun homeHasNoAppBar() {
        val activity = open()
        assertEquals(View.GONE, rig.onMain { rig.page(activity).appBar.visibility })
    }

    @Test
    fun theTileIs186WideAt412() = near("tile width", 186f, dp(tile(open())).width())

    @Test
    fun theTileIs89HighAt412() = near("tile height", 89f, dp(tile(open())).height())

    @Test
    fun theTileIs160x76At360() {
        val tile = dp(tile(open(viewport = Viewport.SMALL)))
        near("tile width", 160f, tile.width())
        near("tile height", 76f, tile.height())
    }

    @Test
    fun theTileIsFullWidthAt360Font200() {
        val tile = dp(tile(open(viewport = Viewport.SMALL_200)))
        near("tile width", 328f, tile.width())
    }

    /** Operator 2026-11-15: the To-do list tile is the glasses tile's size, in its row to the right, tall, not wide. */
    @Test
    fun thePluginTileIsTheGlassesTilesSizeBesideIt() {
        val activity = open()
        val glasses = dp(tile(activity))
        val plugin = dp(rig.onMain { checkNotNull(activity.home).pluginTiles.single() })
        near("plugin tile width", glasses.width(), plugin.width())
        near("plugin tile height", glasses.height(), plugin.height())
        near("plugin tile top", glasses.top, plugin.top)
        near("plugin tile left", glasses.right + 8f, plugin.left)
        near("plugin tile right", Viewport.REFERENCE.widthDp - 16f, plugin.right)
    }

    @Test
    fun thePluginTileIsFullWidthBelowTheGlassesTileAtFont200() {
        val activity = open(viewport = Viewport.SMALL_200)
        val glasses = dp(tile(activity))
        val plugin = dp(rig.onMain { checkNotNull(activity.home).pluginTiles.single() })
        near("plugin tile width", glasses.width(), plugin.width())
        near("plugin tile left", glasses.left, plugin.left)
        assertTrue("the plugin tile is not below the glasses tile", plugin.top >= glasses.bottom)
    }

    @Test
    fun tappingThePluginTileOpensTheTodoPage() {
        val activity = open()
        val plugin = rig.onMain { checkNotNull(activity.home).pluginTiles.single() }
        rig.pages.tap(plugin, dp(plugin).width() / 2f)
        rig.settle()
        assertEquals(text(R.string.module_todo_name), rig.title(activity))
    }

    @Test
    fun thePreviewIs380x190From16() {
        val preview = dp(preview(open()))
        near("preview left", 16f, preview.left)
        near("preview width", 380f, preview.width())
        near("preview height", 190f, preview.height())
    }

    @Test
    fun theTileStarts8BelowTheQuickRowAt16() {
        val activity = open()
        val row = rig.onMain { checkNotNull(activity.home).quickRow }
        val zone = dp(rig.onMain { checkNotNull(activity.home).zone })
        near("zone bottom", dp(preview(activity)).bottom + 16f, zone.bottom)
        near("quick row top", zone.bottom + 12f, dp(row).top)
        near("tile top", dp(row).bottom + 8f, dp(tile(activity)).top)
        near("tile left", 16f, dp(tile(activity)).left)
    }

    /** T1.263b r2: the mirror zone is a full-width band, 16 around the mirror, from the top of the page content. */
    @Test
    fun theZoneIsFullWidthAndHoldsTheMirror16FromItsEdges() {
        val activity = open()
        val zone = dp(rig.onMain { checkNotNull(activity.home).zone })
        val mirror = dp(preview(activity))
        near("zone left", 0f, zone.left)
        near("zone right", Viewport.REFERENCE.widthDp.toFloat(), zone.right)
        near("mirror top in the zone", zone.top + 16f, mirror.top)
        near("mirror left in the zone", 16f, mirror.left)
    }

    @Test
    fun withNoGlassesThePreviewIsGoneAndTheTileTakesItsPlace() {
        val activity = open(LINKED.copy(glasses = GlassesState.G0_NOT_PAIRED, battery = BatteryPill.None))
        val preview = preview(activity)
        assertEquals(View.GONE, rig.onMain { preview.visibility })
    }

    @Test
    fun tappingTheTileOpensTheGlassesPage() {
        val activity = open()
        val tile = tile(activity)
        rig.pages.tap(tile, dp(tile).width() / 2f)
        rig.settle()
        assertEquals(text(R.string.app_glasses_title), rig.title(activity))
    }

    @Test
    fun theTileIsOneClickableLabelForTalkBack() {
        val tile = tile(open())
        val battery = rig.target.getString(R.string.app_home_battery_g2_spoken, 87)
        val label = listOf(text(R.string.app_home_glasses), text(R.string.app_home_glasses_connected), battery)
        val separator = text(R.string.app_home_spoken_separator)
        assertEquals(label.joinToString(separator), rig.onMain { tile.contentDescription.toString() })
        rig.onMain {
            val node = AccessibilityNodeInfo()
            tile.onInitializeAccessibilityNodeInfo(node)
            assertTrue("the tile is not clickable for TalkBack", node.isClickable && node.isFocusable)
            assertFalse("the state line is announced twice", tile.stateView.isImportantForAccessibility)
        }
    }

    @Test
    fun rightToLeftPutsTheTileOnTheRight() {
        val activity = open()
        rig.onMain { activity.window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL }
        rig.settle()
        near("tile right edge", 396f, dp(tile(activity)).right)
    }

    @Test
    fun lowIsTheCriticalColourAndTheSameText() {
        val activity = open(LOW)
        val tile = tile(activity)
        val line = rig.onMain { tile.lineViews.single() }
        assertEquals(rig.target.getString(R.string.app_home_battery_g2, 12), rig.onMain { line.text.toString() })
        assertEquals(rig.onMain { KitStyle(activity).critical }, rig.onMain { line.currentTextColor })
    }

    @Test
    fun theTileIsFullWidthAt320WhereAColumnIsUnder156() {
        val activity = open(viewport = Viewport(NARROW_DP, NARROW_H_DP))
        assertTrue("320 dp is not one column", rig.onMain { checkNotNull(activity.home).oneColumn })
        near("tile width", NARROW_DP - 32f, dp(tile(activity)).width())
    }

    @Test
    fun atFont130TheTileFlowsGrowsAndKeepsEveryBatteryLine() {
        val activity = open(WIDEST_LINES, Viewport(412, 915, fontScale = FONT_130))
        val tile = tile(activity)
        val box = dp(tile)
        assertTrue("the split stood at 130 % (spec: flow)", rig.onMain { tile.flowing })
        assertTrue("the tile did not keep the half-row height: ${box.height()}", box.height() >= 89f - SLACK_DP)
        val lines = rig.onMain { tile.lineViews }
        val want =
            listOf(
                rig.target.getString(R.string.app_home_battery_g2, 87),
                rig.target.getString(R.string.app_glasses_battery_case, 24),
            )
        assertEquals(want, rig.onMain { lines.map { it.text.toString() } })
        ScreenConformance().shoot("case-charge-home-tile-font130", logcat = true)
        lines.forEach { line ->
            val at = dp(line)
            assertTrue("${line.text} is clipped: $at in $box", box.contains(at))
            assertEquals(0, rig.onMain { line.layout?.getEllipsisCount(0) ?: 0 })
        }
    }

    @Test
    fun theProgressBarWaitsTwoSecondsOfConnecting() {
        val activity = open(LINKED)
        render(activity, LINKED.copy(link = LinkRowState.CONNECTING))
        assertNull("the bar showed before 2 s", rig.onMain { rig.page(activity).progress })
        Thread.sleep(PAST_TWO_S_MS)
        assertNotNull("no bar after 2 s of Connecting", rig.onMain { rig.page(activity).progress })
        render(activity, LINKED)
        assertNull("the bar stayed after Connected", rig.onMain { rig.page(activity).progress })
    }

    private fun text(id: Int): String = rig.target.getString(id)

    private companion object {
        const val SLACK_DP = 1f
        const val PAST_TWO_S_MS = 2_200L
        const val NARROW_DP = 320
        const val NARROW_H_DP = 640
        const val FONT_130 = 1.3f
        val LINKED =
            HomeFacts(
                LinkRowState.UP,
                null,
                GlassesState.G5_CONNECTED,
                BatteryPill.Level(87, low = false, charging = false),
            )
        val LOW =
            LINKED.copy(
                glasses = GlassesState.G5L_LOW_BATTERY,
                battery = BatteryPill.Level(12, low = true, charging = false),
            )

        // F4: G + C in the case, G + R out of it, never all three; the in-case state with the longest word, the ring
        // level given but never shown, so the split still has to flow at 130 %.
        val WIDEST_LINES = LINKED.copy(glasses = GlassesState.G5D_CHARGING_IN_CASE, caseLevel = 24, ringLevel = 36)
    }
}
