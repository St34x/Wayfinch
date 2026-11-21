// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.app.Activity
import android.widget.TextView
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.shell.kit.SectionHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * Break attempts with very long texts and the narrowest window the kit may meet (320 dp wide at font 200 %): every
 * text is cut with an ellipsis or wraps, nothing is pushed out of its card, the app bar keeps its height, and the
 * switch track stays whole.
 */
class KitLongTextInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val pages = KitPages(rig)
    private val narrow200 = Viewport(320, 568, fontScale = 2f)

    private val sentence = "Allow Hermes to keep the glasses link running in the background while the screen is off. "
    private val long = sentence.repeat(4)
    private val unbroken = "W".repeat(120)

    private fun TextView.ellipsizedLastLine(): Boolean = layout.getEllipsisCount(lineCount - 1) > 0

    private fun pageWith(
        a: Activity,
        s: KitStyle,
        title: CharSequence = "Settings",
        fill: (PageFrame, Card) -> Unit,
    ): PageFrame {
        val card = Card(a, s)
        val page = PageFrame(a, s, title)
        fill(page, card)
        page.addBlock(card)
        return page
    }

    private fun row(
        a: Activity,
        s: KitStyle,
        content: RowContent,
    ) = ListRow(a, s, content).also { it.setOnClickListener { } }

    @Test
    fun aVeryLongAppBarTitleEndsWithAnEllipsisOnOneLineAndTheBarKeepsItsHeight() {
        listOf(Viewport.SMALL_200, narrow200).forEach { viewport ->
            val (_, page) = pages.show(viewport) { a, s -> PageFrame(a, s, long, {}) }
            val title = page.appBar.titleView
            assertEquals("one title line at ${viewport.label}", 1, title.lineCount)
            assertTrue("the title is cut with an ellipsis at ${viewport.label}", title.ellipsizedLastLine())
            KitChecks.height(page.appBar, 64)
            KitChecks.near("title right edge", viewport.widthDp - title.boundsDp().right, 16f)
        }
    }

    @Test
    fun aLongSectionHeaderStaysInsideTheMarginsAndIsNotCut() {
        listOf(Viewport.SMALL_200, narrow200).forEach { viewport ->
            val (_, page) =
                pages.show(viewport) { a, s ->
                    pageWith(a, s) { p, card ->
                        p.addSection(long)
                        card.addRow(row(a, s, RowContent("Row")))
                    }
                }
            val header = page.all<SectionHeader>().single()
            val box = header.boundsDp()
            assertTrue("header right ${box.right} at ${viewport.label}", box.right <= viewport.widthDp - 16f + 0.6f)
            val room = header.height - header.compoundPaddingTop - header.compoundPaddingBottom
            val text = header.layout.height
            assertTrue("the header text is cut: $text px in $room px", text <= room + 2)
        }
    }

    @Test
    fun aLongSwitchRowTitleLeavesTheTrackWholeAtTheRightEdge() {
        listOf(Viewport.SMALL_200, narrow200).forEach { viewport ->
            val (_, page) =
                pages.show(viewport) { a, s ->
                    pageWith(a, s) { _, card -> card.addRow(switchRowOf(a, s, long)) }
                }
            val row = page.allSwitchRows().single()
            val track = checkNotNull(row.switchView).boundsDp()
            KitChecks.near("track width at ${viewport.label}", track.width(), 52f)
            KitChecks.near("track height at ${viewport.label}", track.height(), 32f)
            KitChecks.near("track right at ${viewport.label}", viewport.widthDp - track.right, 32f)
            assertTrue("title ends before the track", row.titleView.boundsDp().right <= track.left + 0.6f)
            KitChecks.atLeastHeight(row, 72)
        }
    }

    @Test
    fun aLongRowValueIsCutAndNeverSqueezesTheTitleOutOfTheRow() {
        val (_, page) =
            pages.show(Viewport.SMALL) { a, s ->
                pageWith(a, s) { _, card ->
                    card.addRow(row(a, s, RowContent("Server", trailing = RowTrailing.Value(long, chevron = true))))
                }
            }
        val row = page.all<ListRow>().single()
        val value = row.all<TextView>().last { it.text == long }
        assertTrue("the long value is cut with an ellipsis", value.ellipsizedLastLine())
        assertEquals("the title \"Server\" keeps one line", 1, row.titleView.lineCount)
        assertTrue("the title is not cut", row.titleView.layout.getEllipsisCount(0) == 0)
        val chevron = checkNotNull(row.chevronView).boundsDp()
        KitChecks.near("chevron right", 360 - chevron.right, 32f)
    }

    @Test
    fun aRowTitleWithNoSpacesWrapsInsideItsRow() {
        listOf(Viewport.SMALL_200, narrow200).forEach { viewport ->
            val (_, page) =
                pages.show(viewport) { a, s ->
                    pageWith(a, s) { _, card ->
                        card.addRow(row(a, s, RowContent(unbroken, "summary", trailing = RowTrailing.Chevron)))
                    }
                }
            val row = page.all<ListRow>().single()
            assertTrue("title right edge", row.titleView.boundsDp().right <= row.boundsDp().right + 0.6f)
            KitChecks.near("row right at ${viewport.label}", viewport.widthDp - row.boundsDp().right, 32f)
            val chevron = checkNotNull(row.chevronView).boundsDp()
            KitChecks.near("chevron width", chevron.width(), 24f)
            KitChecks.near("chevron right", viewport.widthDp - chevron.right, 32f)
        }
    }

    @Test
    fun aPageOfLongTextsConformsToTheScreenRulesAtFont200() {
        listOf(Viewport.SMALL_200, narrow200, Viewport.REFERENCE_200).forEach { viewport ->
            val (activity, _) =
                pages.show(viewport) { a, s ->
                    pageWith(a, s, title = long) { p, card ->
                        p.addSection(long)
                        val both = RowTrailing.Value(long, chevron = true)
                        card.addRow(row(a, s, RowContent(long, long, trailing = both)))
                        card.addRow(switchRowOf(a, s, long))
                        card.addRow(row(a, s, RowContent(unbroken, trailing = RowTrailing.Chevron)))
                    }
                }
            val report = ScreenConformance().inspect(activity, "kit-long", viewport)
            val broken = report.findings.filterNot { KitChecks.flushRows(it) }
            assertTrue("T1.380 rules broken: ${report.summary()}", broken.isEmpty())
        }
    }

    @Test
    fun aLongRowTitleEndsWithAnEllipsisAfterTwoLinesAtFont200() {
        val (_, page) =
            pages.show(Viewport.SMALL_200) { a, s ->
                pageWith(a, s) { _, card -> card.addRow(row(a, s, RowContent(long, trailing = RowTrailing.Chevron))) }
            }
        val title = page.all<ListRow>().single().titleView
        assertTrue("title has ${title.lineCount} lines", title.lineCount <= 2)
        assertTrue("the last title line ends with an ellipsis", title.ellipsizedLastLine())
    }
}
