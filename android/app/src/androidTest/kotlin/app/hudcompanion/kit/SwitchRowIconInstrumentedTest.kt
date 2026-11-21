// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.widget.ImageView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * The optional leading icon of a kit switch row (NF-5b; a [ListRow] with a [RowTrailing.Switch] since DS-12): a row
 * without one is the row it was before the slot existed (its text starts where a [ListRow] without an icon starts it,
 * no image view, the same height, the switch at the same place), a row with one shows a 24 dp image and starts its
 * text 40 dp from the row's edge.
 */
class SwitchRowIconInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun show(build: (Activity, KitStyle) -> List<ListRow>): Triple<Activity, KitStyle, List<ListRow>> {
        val activity = rig.show(Viewport.REFERENCE)
        lateinit var style: KitStyle
        var rows: List<ListRow> = emptyList()
        instrumentation.runOnMainSync {
            style = KitStyle(activity)
            rows = build(activity, style)
            val card = Card(activity, style).also { c -> rows.forEach { c.addRow(it) } }
            activity.setContentView(PageFrame(activity, style, "Icon slot").also { it.addBlock(card) })
        }
        Thread.sleep(SETTLE_MS)
        return Triple(activity, style, rows)
    }

    private fun xOf(view: View): Int = IntArray(2).also { view.getLocationOnScreen(it) }[0]

    @Test
    fun aSwitchRowWithoutAnIconIsTheRowItWasBefore() {
        val (_, style, rows) =
            show { a, s ->
                listOf(
                    switchRowOf(a, s, "Plain"),
                    ListRow(a, s, RowContent("Plain", summary = "Off")),
                )
            }
        val (plain, reference) = rows
        assertTrue("no image view in the row", plain.allViews().none { it is ImageView })
        assertEquals("the text starts at the row's edge", 0, plain.textStartPx())
        assertEquals("the title is where the list row puts it", xOf(reference.titleView), xOf(plain.titleView))
        assertEquals("the same height as the two-line list row", reference.height, plain.height)
        assertEquals("72 dp, the two-line row", style.px(ROW_TWO_LINE_DP), plain.height)
        val track = checkNotNull(plain.switchView)
        assertEquals("the switch is at the right edge", xOf(plain) + plain.width, xOf(track) + track.width)
    }

    @Test
    fun aSwitchRowWithAnIconShowsItAt24DpAndStartsTheTextAt40Dp() {
        val (_, style, rows) =
            show { a, s ->
                listOf(ListRow(a, s, RowContent("Moon", icon = square(a, s), trailing = RowTrailing.Switch())))
            }
        val row = rows.single()
        val image = row.allViews().filterIsInstance<ImageView>().single()
        assertEquals(style.px(ICON_DP), image.width)
        assertEquals(style.px(ICON_DP), image.height)
        assertEquals(style.px(TEXT_START_DP), row.textStartPx())
        assertEquals(xOf(row) + style.px(TEXT_START_DP), xOf(row.titleView))
    }

    /** A plain 24 dp square as the row's image: the slot is the kit's, what is drawn in it is the screen's. */
    private fun square(
        activity: Activity,
        style: KitStyle,
    ): BitmapDrawable {
        val box = style.px(ICON_DP)
        val bitmap = Bitmap.createBitmap(box, box, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.RED) }
        return BitmapDrawable(activity.resources, bitmap)
    }

    private companion object {
        private const val SETTLE_MS = 1_000L
        private const val ICON_DP = 24
        private const val TEXT_START_DP = 40
        private const val ROW_TWO_LINE_DP = 72
    }
}
