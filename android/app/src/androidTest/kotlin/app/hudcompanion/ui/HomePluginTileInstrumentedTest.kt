// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.kit.all
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PluginTile
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.ui.pages.HomeFacts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import kotlin.math.abs

/**
 * The Home plugin tile on the emulator (operator review 2026-11-15): no kind label (`Plugin` is gone) and one template
 * with the glasses tile: with the glasses tile in its split layout (connected, battery lines) the plugin tile has the
 * same size, its icon the same left/top and size and ink, its title the same left and baseline as the glasses tile's
 * state line (all within 1 dp), and the chevron of the row banner (`Hermes link is not running`: the same size, the
 * same distance from the card's end edge) at the end of the icon's row, centred on the icon. The To-do tile shows the
 * To-do icon (variant B, operator 2026-11-15). Two dark-theme screenshots at 412 dp (`T1380SHOT home-plugin-tile-*` in
 * logcat).
 */
class HomePluginTileInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val nightBefore = display.shell("cmd uimode night").trim()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @After
    fun backToTheNightModeOfBefore() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun open(
        facts: HomeFacts = STOPPED,
        dark: Boolean = false,
    ): ShellActivity {
        display.shell("cmd uimode night ${if (dark) "yes" else "no"}")
        Thread.sleep(NIGHT_MS)
        val activity = rig.show(Viewport.REFERENCE)
        rig.onMain { checkNotNull(activity.home).render(facts) }
        rig.settle()
        return activity
    }

    private fun plugin(activity: ShellActivity): PluginTile =
        rig.onMain { checkNotNull(activity.home).pluginTiles.single() }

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

    private fun shownTexts(view: View): List<String> =
        rig.onMain { view.all<TextView>().filter { it.isShown && it.text.isNotBlank() }.map { it.text.toString() } }

    @Test
    fun theTileShowsItsTitleAndNoKindLabel() {
        val tile = plugin(open())
        assertEquals(listOf(rig.target.getString(R.string.module_todo_name)), shownTexts(tile))
        assertFalse("a kind label is on the tile", shownTexts(tile).any { it.equals("Plugin", ignoreCase = true) })
    }

    @Test
    fun theChevronIsTheBannerChevronCentredAtTheEnd() {
        val activity = open()
        val tile = plugin(activity)
        val row = rig.onMain { checkNotNull(activity.home).banner.all<ListRow>().single() }
        val bannerChevron = dp(checkNotNull(row.chevronView) { "the banner has no chevron" })
        val banner = dp(row)
        val box = dp(tile)
        val chevron = dp(tile.chevronView)
        near("chevron width", bannerChevron.width(), chevron.width())
        near("chevron height", bannerChevron.height(), chevron.height())
        near("chevron to the end edge", banner.right - bannerChevron.right, box.right - chevron.right)
        near("chevron to the end edge", 16f, box.right - chevron.right)
        near("chevron centred on the icon row", dp(checkNotNull(tile.iconView)).centerY(), chevron.centerY())
    }

    @Test
    fun theTitleSitsUnderTheIconAtTheGlassesTileStateLine() {
        val activity = open(CONNECTED)
        val tile = plugin(activity)
        val glasses = rig.onMain { checkNotNull(activity.home).tile }
        assertFalse("the glasses tile must be in the split layout to be the sample", rig.onMain { glasses.flowing })
        near("title start", dp(glasses.stateView).left - dp(glasses).left, dp(tile.titleView).left - dp(tile).left)
        near("title start", dp(tile).left + 12f, dp(tile.titleView).left)
        val want = baselineDp(glasses.stateView) - dp(glasses).top
        near("title baseline", want, baselineDp(tile.titleView) - dp(tile).top)
        near("title 4 below the icon", dp(checkNotNull(tile.iconView)).bottom + 4f, dp(tile.titleView).top)
        assertTrue("the title runs under the chevron", dp(tile.titleView).top >= dp(tile.chevronView).bottom)
    }

    private fun baselineDp(view: TextView): Float {
        val inView = rig.onMain { view.baseline / view.resources.displayMetrics.density }
        return dp(view).top + inView
    }

    @Test
    fun theTodoTileHasTheTodoIconAtTheGlassesTileIconPlace() {
        val activity = open(CONNECTED)
        val tile = plugin(activity)
        val icon = checkNotNull(tile.iconView) { "the To-do tile has no icon" }
        val glasses = rig.onMain { checkNotNull(activity.home).tile }
        val sample = glyphOf(glasses)
        val box = dp(tile)
        val at = dp(icon)
        near("tile height", dp(glasses).height(), box.height())
        near("tile width", dp(glasses).width(), box.width())
        near("icon width", dp(sample).width(), at.width())
        near("icon height", dp(sample).height(), at.height())
        near("icon width is 24 dp", 24f, at.width())
        near("icon left", dp(sample).left - dp(glasses).left, at.left - box.left)
        near("icon top", dp(sample).top - dp(glasses).top, at.top - box.top)
        near("icon from the start edge", 12f, at.left - box.left)
        assertTrue("the icon draws nothing", inkOf(icon).isNotEmpty())
        assertEquals("the icon ink is the glasses icon's ink", inkOf(sample), inkOf(icon))
    }

    private fun glyphOf(card: View): View =
        rig.onMain { card.all<View>().first { it.javaClass.simpleName == "GlyphView" } }

    /** The distinct ARGB values the view draws (not transparent): its ink. */
    private fun inkOf(view: View): Set<Int> =
        rig.onMain {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            pixels.filter { it ushr 24 != 0 }.toSet()
        }

    @Test
    fun talkBackHearsTheTitleAsOneButton() {
        val tile = plugin(open())
        assertEquals(rig.target.getString(R.string.module_todo_name), rig.onMain { tile.contentDescription.toString() })
        rig.onMain {
            val node = AccessibilityNodeInfo()
            tile.onInitializeAccessibilityNodeInfo(node)
            assertTrue("the tile is not clickable for TalkBack", node.isClickable && node.isFocusable)
            assertFalse("the title is announced twice", tile.titleView.isImportantForAccessibility)
        }
    }

    /** Planted negative: a kind label put back into the tile is a notice line on Home ([homeNotices]). */
    @Test
    fun aKindLabelPutBackIntoTheTileIsANotice() {
        val activity = open()
        val found =
            rig.onMain {
                val home = checkNotNull(activity.home)
                val before = homeNotices(home)
                val title = home.pluginTiles.single().titleView
                val column = title.parent as LinearLayout
                column.addView(TextView(activity).apply { text = PLANTED })
                before to homeNotices(home)
            }
        val todo = rig.target.getString(R.string.module_todo_name)
        assertFalse("the plugin tile's title is a notice", todo in found.first)
        assertEquals("a label in the tile is a notice", found.first + PLANTED, found.second)
    }

    @Test
    fun screenshotsDarkAt412() {
        val shots = ScreenConformance()
        for ((name, facts) in listOf("stopped" to STOPPED, "connected" to CONNECTED)) {
            val activity = open(facts, dark = true)
            val night = rig.onMain { activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK }
            assertEquals("dark theme", Configuration.UI_MODE_NIGHT_YES, night)
            assertTrue(shots.shoot("home-plugin-tile-$name-dark-412", logcat = true).length() > 0)
        }
    }

    private companion object {
        const val NIGHT_MS = 2_000L
        const val SLACK_DP = 1f
        const val PLANTED = "Plugin"
        val STOPPED = HomeFacts(LinkRowState.STOPPED, null, GlassesState.G9_PAIRED_IDLE, BatteryPill.None)
        val CONNECTED =
            HomeFacts(
                LinkRowState.UP,
                null,
                GlassesState.G5_CONNECTED,
                BatteryPill.Level(87, low = false, charging = false),
                caseLevel = 24,
                ringLevel = 36,
            )
    }
}
