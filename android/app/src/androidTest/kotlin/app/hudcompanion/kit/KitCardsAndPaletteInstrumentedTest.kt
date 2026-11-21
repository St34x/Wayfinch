// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.app.Activity
import android.content.res.Configuration
import android.view.ViewGroup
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import app.hudcompanion.uitokens.generated.Color as TokenColor

/**
 * Break attempts on the space between separate cards and on the flush-rows exception of `KitChecks.flushRows`
 * (rows of one card are 1 dp apart on purpose; two cards must still be 16 dp apart and never hide a gap), and on the
 * light and dark palettes.
 */
class KitCardsAndPaletteInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val pages = KitPages(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun row(
        a: Activity,
        s: KitStyle,
    ) = ListRow(a, s, RowContent("Row")).also { it.setOnClickListener { } }

    private fun twoCards(
        a: Activity,
        s: KitStyle,
        glue: (Card) -> Unit = {},
    ): PageFrame {
        val first = Card(a, s).also { it.addRow(row(a, s)) }
        val second = Card(a, s).also { it.addRow(row(a, s)) }
        return PageFrame(a, s, "Cards").also {
            it.addBlock(first)
            it.addBlock(second)
            glue(second)
        }
    }

    private fun findings(glue: (Card) -> Unit): List<Finding> {
        val (activity, page) = pages.show(Viewport.REFERENCE) { a, s -> twoCards(a, s, glue) }
        val all = ScreenConformance().inspect(activity, "kit-cards", Viewport.REFERENCE).findings
        return all.filterNot { KitChecks.flushRowsOfOneCard(it, page) }
    }

    @Test
    fun twoSeparateCardsOfOnePageAreSixteenDpApartAndTheirRowsFarApart() {
        val (_, page) = pages.show(Viewport.REFERENCE) { a, s -> twoCards(a, s) }
        val cards = page.all<Card>()
        KitChecks.near("gap between two cards", cards[1].boundsDp().top - cards[0].boundsDp().bottom, 16f)
        val rows = page.all<ListRow>()
        val rowsGap = rows[1].boundsDp().top - rows[0].boundsDp().bottom
        assertTrue("rows of two cards are $rowsGap dp apart", rowsGap >= 16f)
        assertEquals("a clean two-card page has no finding", emptyList<Finding>(), findings { })
    }

    @Test
    fun aCardOfOneRowIsExactlyAsTallAsThatRow() {
        val (_, page) =
            pages.show(Viewport.REFERENCE) { a, s ->
                PageFrame(a, s, "Cards").also {
                    it.addBlock(Card(a, s).also { card -> card.addRow(row(a, s)) })
                }
            }
        val card = page.all<Card>().single()
        KitChecks.near("height of a card with one 56 dp row", card.boundsDp().height(), 56f)
    }

    @Test
    fun twoCardsGluedTogetherAreRefusedByTheGapCheck() {
        val (_, page) =
            pages.show(Viewport.REFERENCE) { a, s ->
                twoCards(a, s) { (it.layoutParams as ViewGroup.MarginLayoutParams).topMargin = 0 }
            }
        val cards = page.all<Card>()
        val gap = cards[1].boundsDp().top - cards[0].boundsDp().bottom
        try {
            KitChecks.near("gap between two cards", gap, 16f)
        } catch (expected: AssertionError) {
            return
        }
        throw AssertionError("a gap of $gap dp between two cards passed the 16 dp check")
    }

    @Test
    fun rowsOfOneCardAreTheOnlyFlushRowsThatTheExceptionAllows() {
        val flush = findings { }
        assertEquals(emptyList<Finding>(), flush)
        val overlapping = findings { (it.layoutParams as ViewGroup.MarginLayoutParams).topMargin = -60 }
        assertTrue(
            "overlapping cards are no finding: $overlapping",
            overlapping.any { it.rule == ConformanceRule.NEIGHBOUR_GAP },
        )
    }

    @Test
    fun rowsOfTwoOverlappingCardsAreNotTakenForFlushRowsOfOneCard() {
        val hidden = findings { (it.layoutParams as ViewGroup.MarginLayoutParams).topMargin = -47 }
        assertTrue(
            "two cards overlapping by 47 dp (rows 1 dp apart) raised no finding: the exception reads them as one card",
            hidden.isNotEmpty(),
        )
    }

    @Test
    fun theCardsAndThePageDrawTheDarkTokensOnTheScreenAndTheLightOnesInTheLightTheme() {
        val target = instrumentation.targetContext
        listOf(true, false).forEach { dark ->
            val (_, page) =
                pages.show(Viewport.REFERENCE) { a, _ ->
                    val config = Configuration(a.resources.configuration)
                    config.uiMode =
                        (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    val themed = a.createConfigurationContext(config)
                    val style = KitStyle(themed)
                    PageFrame(themed, style, "Theme").also {
                        val card = Card(themed, style)
                        card.addRow(ListRow(themed, style, RowContent("Row")))
                        it.addBlock(card)
                    }
                }
            val shot = pages.screenshot()
            val card = page.all<Card>().single()
            val surface = if (dark) TokenColor.PhoneDark.SURFACE else TokenColor.Phone.SURFACE
            val background = if (dark) TokenColor.PhoneDark.BACKGROUND else TokenColor.Phone.BACKGROUND
            val onCard = pages.pixel(shot, card, card.boundsDp().width() / 2f, 8f) and 0xFFFFFF
            val onPage = pages.pixel(shot, page, 200f, 880f) and 0xFFFFFF
            assertEquals("card colour, dark=$dark", surface.toInt() and 0xFFFFFF, onCard)
            assertEquals("page colour, dark=$dark", background.toInt() and 0xFFFFFF, onPage)
        }
        assertTrue(target.packageName.isNotEmpty())
    }

    @Test
    fun textAndShapeColoursReachTheContrastOfWcagInBothPalettes() {
        val target = instrumentation.targetContext
        val failures = mutableListOf<String>()
        listOf(true, false).forEach { dark ->
            val config = Configuration(target.resources.configuration)
            config.uiMode =
                (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
            val s = KitStyle(target.createConfigurationContext(config))
            val text =
                mapOf(
                    "on_surface on surface" to (s.onSurface to s.surface),
                    "on_surface on background" to (s.onSurface to s.background),
                    "muted on surface" to (s.muted to s.surface),
                    "muted on background" to (s.muted to s.background),
                    "on_accent on accent" to (s.onAccent to s.accent),
                )
            val shapes =
                mapOf(
                    "accent track on surface" to (s.accent to s.surface),
                    "off switch edge on surface" to (s.outline to s.surface),
                    "icon tint on surface" to (s.iconTint to s.surface),
                    "icon tint on background" to (s.iconTint to s.background),
                )
            text.forEach { (name, pair) ->
                if (contrast(pair.first, pair.second) < TEXT_RATIO) failures += "dark=$dark $name ${ratio(pair)} < 4.5"
            }
            shapes.forEach { (name, pair) ->
                if (contrast(pair.first, pair.second) < SHAPE_RATIO) failures += "dark=$dark $name ${ratio(pair)} < 3"
            }
        }
        assertTrue("contrast below WCAG: $failures", failures.isEmpty())
    }

    private fun ratio(pair: Pair<Int, Int>): String = "%.2f".format(contrast(pair.first, pair.second))

    private companion object {
        const val TEXT_RATIO = 4.5
        const val SHAPE_RATIO = 3.0
    }
}
