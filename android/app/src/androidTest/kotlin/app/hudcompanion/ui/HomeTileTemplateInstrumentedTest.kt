// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.graphics.PointF
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.HomeTile
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PluginIcons
import app.hudcompanion.shell.kit.PluginTile
import app.hudcompanion.shell.kit.PluginTileSpec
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
 * The one Home tile template on the emulator (operator 2026-11-15: every tile of the grid below the mirror is the same
 * shape and layout): the glasses tile, the plugin tile and the small tiles of the quick row are one [HomeTile], so the
 * icon and the text line stand at the same place in each tile of one height (all within 1 dp, measured from the tile's
 * own top-left corner). The small quick tiles are its one named variant, centred (operator 2026-11-16): they keep the
 * glasses tile's rows (icon top, label baseline) and centre horizontally (`QuickRowInstrumentedTest` measures that).
 * A synthetic grid of four plugin specs (one without an icon) shows the same for tiles made
 * from data alone. The Brightness slider tile is the one named variant of another layout (it is a slider, not a tile).
 */
class HomeTileTemplateInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val nightBefore = display.shell("cmd uimode night").trim()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @After
    fun backToTheNightModeOfBefore() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    /** Where the parts of a tile stand, in dp from the tile's own top-left corner. */
    private class Spot(
        val icon: PointF?,
        val line: PointF,
        val height: Float,
    )

    private fun open(): ShellActivity {
        display.shell("cmd uimode night yes")
        Thread.sleep(NIGHT_MS)
        val activity = rig.show(Viewport.REFERENCE)
        rig.onMain { checkNotNull(activity.home).render(CONNECTED) }
        rig.settle()
        return activity
    }

    private fun dp(view: View): RectF =
        rig.onMain {
            val at = IntArray(2).also { view.getLocationInWindow(it) }
            val d = view.resources.displayMetrics.density
            RectF(at[0] / d, at[1] / d, (at[0] + view.width) / d, (at[1] + view.height) / d)
        }

    private fun spot(tile: HomeTile): Spot {
        val box = dp(tile)
        val icon = tile.iconView?.let { dp(it) }
        val line = dp(tile.lineView)
        val inLine = rig.onMain { tile.lineView.baseline / tile.resources.displayMetrics.density }
        return Spot(
            icon?.let { PointF(it.left - box.left, it.top - box.top) },
            PointF(line.left - box.left, line.top + inLine - box.top),
            box.height(),
        )
    }

    /** The positions that differ by more than 1 dp; every tile is checked before the test fails. */
    private val problems = mutableListOf<String>()

    private fun same(
        what: String,
        want: Float,
        got: Float,
    ) {
        if (abs(want - got) > SLACK_DP) problems += "$what: $got dp, want $want"
    }

    private fun assertNoProblems() = assertTrue(problems.joinToString("; "), problems.isEmpty())

    private fun sameSpot(
        name: String,
        want: Spot,
        got: Spot,
    ) {
        same("$name tile height", want.height, got.height)
        same("$name icon left", checkNotNull(want.icon).x, checkNotNull(got.icon).x)
        same("$name icon top", checkNotNull(want.icon).y, checkNotNull(got.icon).y)
        same("$name text line left", want.line.x, got.line.x)
        same("$name text line baseline", want.line.y, got.line.y)
    }

    /** The centred quick tiles (operator 2026-11-16) keep the sample's rows; their left is their own. */
    private fun sameRows(
        name: String,
        want: Spot,
        got: Spot,
    ) {
        same("$name tile height", want.height, got.height)
        same("$name icon top", checkNotNull(want.icon).y, checkNotNull(got.icon).y)
        same("$name text line baseline", want.line.y, got.line.y)
    }

    @Test
    fun theGlassesTileAndThePluginTileStandTheirIconAndTextAtTheSamePlaceAndTheQuickTilesOnTheSameRows() {
        val activity = open()
        val home = rig.onMain { checkNotNull(activity.home) }
        val glasses = rig.onMain { home.tile }
        assertFalse("the glasses tile must be stacked to be the sample", rig.onMain { glasses.flowing })
        val sample = spot(glasses)
        sameSpot("To-do tile", sample, spot(rig.onMain { home.pluginTiles.single() }))
        val quick =
            rig.onMain {
                listOf("Silent mode tile" to home.quickRow.silent, "Screen position tile" to home.quickRow.position)
            }
        quick.forEach { (name, tile) -> sameRows(name, sample, spot(tile as HomeTile)) }
        same("glasses tile icon left", 12f, checkNotNull(sample.icon).x)
        same("glasses tile text line left", 12f, sample.line.x)
        assertNoProblems()
    }

    @Test
    fun tilesMadeFromFourSpecsStandTheirIconTitleAndChevronAtTheSamePlace() {
        val activity = open()
        val glasses = rig.onMain { checkNotNull(activity.home).tile }
        val widthPx = rig.onMain { glasses.width }
        val specs =
            listOf(
                PluginTileSpec("To-do list", PluginIcons.TODO),
                PluginTileSpec("Notes", PluginIcons.TODO),
                PluginTileSpec("Calendar", null),
                PluginTileSpec("Reminders", PluginIcons.TODO),
            )
        val tiles =
            rig.onMain {
                val style = KitStyle(activity)
                val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                val made = specs.map { PluginTile(activity, style, it) }
                made.chunked(2).forEach { pair ->
                    val row = LinearLayout(activity)
                    pair.forEach { row.addView(it, LinearLayout.LayoutParams(widthPx, WRAP)) }
                    column.addView(row)
                }
                activity.addContentView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, WRAP))
                made
            }
        rig.settle()
        assertFalse("the glasses tile must be stacked to be the sample", rig.onMain { glasses.flowing })
        val sample = spot(glasses)
        tiles.forEachIndexed { index, tile ->
            val at = spot(tile)
            same("tile $index height", sample.height, at.height)
            same("tile $index text line left", sample.line.x, at.line.x)
            same("tile $index text line baseline", sample.line.y, at.line.y)
            if (specs[index].icon != null) {
                same("tile $index icon left", checkNotNull(sample.icon).x, checkNotNull(at.icon).x)
                same("tile $index icon top", checkNotNull(sample.icon).y, checkNotNull(at.icon).y)
            }
            val box = dp(tile)
            val chevron = dp(tile.chevronView)
            same("tile $index chevron to the end edge", 16f, box.right - chevron.right)
            same("tile $index chevron row", checkNotNull(sample.icon).y + ICON_DP / 2, chevron.centerY() - box.top)
        }
        assertNoProblems()
        assertEquals("a spec without an icon has none", null, tiles[2].iconView)
    }

    private companion object {
        const val NIGHT_MS = 2_000L
        const val SLACK_DP = 1f
        const val ICON_DP = 24f
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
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
