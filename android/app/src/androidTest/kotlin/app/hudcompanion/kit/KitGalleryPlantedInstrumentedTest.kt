// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.LinearLayout
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.ConformanceRule
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Finding
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * Planted negatives of `KitGalleryInstrumentedTest`: each rule of [KitChecks] is run twice on a page built the same
 * way, once as the kit builds it (the control, must pass) and once with one measurement made wrong (must be rejected).
 * A rule that passes the plant, or fails the control, shows up here.
 */
class KitGalleryPlantedInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val width = Viewport.REFERENCE.widthDp

    /** Shows [build]'s page in a fresh gallery activity at 412 x 915 and returns it, laid out. */
    private fun show(build: (Activity, KitStyle) -> PageFrame): PageFrame = showIn(build).second

    private fun showIn(build: (Activity, KitStyle) -> PageFrame): Pair<Activity, PageFrame> {
        val activity = rig.show(Viewport.REFERENCE)
        var page: PageFrame? = null
        instrumentation.runOnMainSync {
            page = build(activity, KitStyle(activity))
            activity.setContentView(page)
        }
        Thread.sleep(1_000)
        return activity to checkNotNull(page)
    }

    /** The T1.380 findings of [build]'s page at 412 x 915. */
    private fun findings(build: (Activity, KitStyle) -> PageFrame): List<Finding> {
        val (activity, _) = showIn(build)
        return ScreenConformance().inspect(activity, "kit-planted", Viewport.REFERENCE).findings
    }

    private fun rejected(rule: () -> Unit) {
        try {
            rule()
        } catch (expected: AssertionError) {
            return
        }
        fail("the rule accepted the planted defect")
    }

    private fun row(
        a: Activity,
        s: KitStyle,
    ) = ListRow(a, s, RowContent("Row")).also { it.setOnClickListener { } }

    private fun pageOf(
        a: Activity,
        s: KitStyle,
        block: (Card) -> Unit = {},
        rowOf: ListRow = row(a, s),
    ): PageFrame {
        val card = Card(a, s).also { it.addRow(rowOf) }
        block(card)
        return PageFrame(a, s, "Planted").also { it.addBlock(card) }
    }

    @Test
    fun aRowOf44DpIsNotARowOf56() {
        KitChecks.height(show { a, s -> pageOf(a, s) }.all<ListRow>().single(), 56)
        val plant =
            show {
                a,
                s,
                ->
                pageOf(
                    a,
                    s,
                    rowOf =
                        row(a, s).apply {
                            minimumHeight = s.px(44)
                            setPadding(0, 0, 0, 0)
                        },
                )
            }
        rejected { KitChecks.height(plant.all<ListRow>().single(), 56) }
        rejected { KitChecks.atLeastHeight(plant.all<ListRow>().single(), 56) }
    }

    @Test
    fun aTargetOf40DpIsRefused() {
        KitChecks.targets(show { a, s -> pageOf(a, s) })
        val plant =
            show {
                a,
                s,
                ->
                pageOf(
                    a,
                    s,
                    rowOf =
                        row(a, s).apply {
                            minimumHeight = s.px(40)
                            setPadding(0, 0, 0, 0)
                        },
                )
            }
        rejected { KitChecks.targets(plant) }
    }

    @Test
    fun aCardOfRadius8OrPadding12IsRefused() {
        KitChecks.cardShape(show { a, s -> pageOf(a, s) }.all<Card>().single())
        val radius8 =
            show { a, s ->
                pageOf(a, s, { it.background = GradientDrawable().apply { cornerRadius = s.px(8).toFloat() } })
            }
        rejected { KitChecks.cardShape(radius8.all<Card>().single()) }
        val padding12 = show { a, s -> pageOf(a, s, { it.setPadding(s.px(12), s.px(12), s.px(12), s.px(12)) }) }
        rejected { KitChecks.cardShape(padding12.all<Card>().single()) }
    }

    @Test
    fun aCardPaddedAboveAndBelowIsRefusedAndTakesItsRowsOffTheEdges() {
        val control = show { a, s -> pageOf(a, s) }.all<Card>().single()
        KitChecks.near("a one-row card is its row", control.boundsDp().height(), 56f)
        val plant = show { a, s -> pageOf(a, s, { it.setPadding(s.px(16), s.px(16), s.px(16), s.px(16)) }) }
        rejected { KitChecks.cardShape(plant.all<Card>().single()) }
        rejected {
            KitChecks.near(
                "a one-row card is its row",
                plant
                    .all<Card>()
                    .single()
                    .boundsDp()
                    .height(),
                56f,
            )
        }
    }

    @Test
    fun anAppBarOf40DpIsNotAnAppBar() {
        KitChecks.appBar(show { a, s -> pageOf(a, s) }.appBar, width)
        val plant = show { a, s -> pageOf(a, s).also { it.appBar.minimumHeight = s.px(40) } }
        rejected { KitChecks.appBar(plant.appBar, width) }
    }

    @Test
    fun aBlockWithA12DpMarginIsRefused() {
        KitChecks.sideMargins(show { a, s -> pageOf(a, s) }.all<Card>().single(), width)
        val plant =
            show { a, s ->
                pageOf(a, s).also {
                    (it.all<Card>().single().layoutParams as LinearLayout.LayoutParams).marginStart =
                        s.px(12)
                }
            }
        rejected { KitChecks.sideMargins(plant.all<Card>().single(), width) }
    }

    @Test
    fun aSwitchRowThatOnlyItsTrackToggles_isNotAWholeRowTarget() {
        val control = show { a, s -> pageOf(a, s, rowOf = switchRowOf(a, s, "Switch")) }.allSwitchRows().single()
        KitChecks.tapToggles(control, xDp = 4f)
        assertFalse("tapped twice: back where it was", control.checked)
        val plant =
            show { a, s ->
                pageOf(
                    a,
                    s,
                    rowOf =
                        switchRowOf(a, s, "Switch").apply {
                            setOnClickListener(null)
                            isClickable = false
                            checkNotNull(switchView).setOnClickListener { checked = !checked }
                        },
                )
            }.allSwitchRows().single()
        rejected { KitChecks.tapToggles(plant, xDp = 4f) }
    }

    /** A card of two action rows, flush with the divider between them; [plant] changes it after both are added. */
    private fun twoRows(
        a: Activity,
        s: KitStyle,
        plant: (Card, ListRow) -> Unit = { _, _ -> },
    ): PageFrame {
        val second = row(a, s)
        return pageOf(a, s, { card ->
            card.addRow(second)
            plant(card, second)
        })
    }

    /** The control: two flush rows give exactly the one finding [KitChecks.flushRows] allows, and nothing else. */
    private fun assertFlushRowsAllowed() {
        val control = findings { a, s -> twoRows(a, s) }
        assertTrue("the control has no flush-row finding: $control", control.any { KitChecks.flushRows(it) })
        assertEquals(emptyList<Finding>(), control.filterNot { KitChecks.flushRows(it) })
    }

    private fun assertGapStays(found: List<Finding>) =
        assertTrue(
            "the planted gap was allowed: $found",
            found.filterNot { KitChecks.flushRows(it) }.any { it.rule == ConformanceRule.NEIGHBOUR_GAP },
        )

    /** What the kit does not allow on a sub-page (back button) built by [build] at 412 x 915. */
    private fun subPageFindings(build: (Activity, KitStyle) -> PageFrame): List<Finding> {
        val (activity, _) = showIn(build)
        val report = ScreenConformance().inspect(activity, "kit-planted-sub", Viewport.REFERENCE)
        return KitChecks.unallowed(report, Viewport.REFERENCE)
    }

    private fun subPage(
        a: Activity,
        s: KitStyle,
        block: (PageFrame) -> Unit = {},
    ): PageFrame =
        PageFrame(a, s, "Planted", onBack = {}).also {
            it.addBlock(Card(a, s).apply { addRow(row(a, s)) })
            block(it)
        }

    /** A 48 dp high target block: placed by [PageFrame.addBlock] it really sits at x 16 (the card's row is at x 32). */
    private fun target(
        a: Activity,
        s: KitStyle,
    ): View =
        View(a).apply {
            setOnClickListener { }
            minimumHeight = s.px(48)
        }

    @Test
    fun aTargetAtX4OnASubPageIsStillAMarginFinding() {
        val control = subPageFindings { a, s -> subPage(a, s) { page -> page.addBlock(target(a, s)) } }
        assertEquals("the control: the back button alone is allowed", emptyList<Finding>(), control)
        val plant =
            subPageFindings { a, s ->
                subPage(a, s) { page ->
                    val glued = target(a, s)
                    page.addBlock(glued)
                    (glued.layoutParams as LinearLayout.LayoutParams).marginStart = s.px(4)
                }
            }
        assertTrue("the planted target at x 4 was allowed: $plant", plant.any { it.rule == ConformanceRule.MARGIN })
    }

    @Test
    fun twoRowsThatOverlapAreNotFlushRows() {
        assertFlushRowsAllowed()
        assertGapStays(
            findings { a, s ->
                twoRows(a, s) { _, second -> (second.layoutParams as LinearLayout.LayoutParams).topMargin = -s.px(4) }
            },
        )
    }

    @Test
    fun aTargetGluedToARowThatIsNoRowIsStillAFinding() {
        assertFlushRowsAllowed()
        assertGapStays(
            findings { a, s ->
                twoRows(a, s) { card, _ ->
                    val glued = View(a).apply { setOnClickListener { } }
                    card.addView(glued, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, s.px(48)))
                }
            },
        )
    }
}
