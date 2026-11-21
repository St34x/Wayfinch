// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.app.Activity
import android.content.res.Configuration
import android.view.View
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.AppBar
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.SectionHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import app.hudcompanion.uitokens.generated.Color as TokenColor

/**
 * T1.379a acceptance on api36: the debug kit gallery at 412 x 915 and 360 x 640 (and 360 x 640 at font 200 %) shows
 * the app bar at 64 dp, cards of radius 12 and padding 16 at 16 dp margins, rows of 56 and 72 dp, a switch row of 72 dp
 * whose whole area toggles it, and a content area that scrolls. The rules are `KitChecks`; the planted negatives
 * (`KitGalleryPlantedInstrumentedTest`) prove each of them can fail. The viewports come from T1.380's [DisplayRig], and
 * T1.380's [ScreenConformance] rules run on the whole gallery at all four viewports (`theGalleryConformsAt*`).
 */
class KitGalleryInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun each(
        viewports: List<Viewport>,
        subPage: Boolean = false,
        check: (Activity, Viewport) -> Unit,
    ) = viewports.forEach { viewport -> check(rig.show(viewport, subPage), viewport) }

    private fun Activity.root(): View = findViewById(android.R.id.content)

    private val both = listOf(Viewport.REFERENCE, Viewport.SMALL)
    private val harness = ScreenConformance()

    @Test
    fun appBarIs64DpWithItsTitleAtX16() =
        each(both) { activity, viewport ->
            val bar = activity.root().all<AppBar>().single()
            KitChecks.appBar(bar, viewport.widthDp)
            KitChecks.near("title left", bar.titleView.boundsDp().left, 16f)
            assertEquals("a single title line", 1, bar.titleView.lineCount)
            assertTrue("a top-level screen has no back button", bar.backButton == null)
        }

    @Test
    fun aSubPageHasABack48DpButtonAtX4AndTheTitleAtX56() =
        each(both, subPage = true) { activity, viewport ->
            val bar = activity.root().all<AppBar>().single()
            val back = checkNotNull(bar.backButton) { "no back button on a sub-page" }.boundsDp()
            KitChecks.near("back left", back.left, 4f)
            KitChecks.near("back width", back.width(), 48f)
            KitChecks.near("back height", back.height(), 48f)
            KitChecks.near("title left", bar.titleView.boundsDp().left, 56f)
            KitChecks.appBar(bar, viewport.widthDp)
        }

    @Test
    fun cardsHaveRadius12AndPadding16AtSideMargins16() =
        each(both) { activity, viewport ->
            val cards = activity.root().all<Card>()
            assertEquals(3, cards.size)
            cards.forEach {
                KitChecks.cardShape(it)
                KitChecks.sideMargins(it, viewport.widthDp)
            }
            activity.root().all<SectionHeader>().forEach {
                KitChecks.near(
                    "header text left",
                    it.boundsDp().left + it.dp(it.paddingLeft),
                    32f,
                )
            }
        }

    @Test
    fun aCardIsExactlyItsRowsAndDividersTall() =
        each(both) { activity, _ ->
            activity.root().all<Card>().forEach { card ->
                val rows = card.all<ListRow>()
                val expected = rows.sumOf { it.boundsDp().height().toDouble() } + (rows.size - 1)
                KitChecks.near("card height for ${rows.size} rows", card.boundsDp().height(), expected.toFloat())
            }
        }

    @Test
    fun rowsAre56DpOneLineAnd72DpWithASummaryAndTheChevronEndsAtTheCardPadding() =
        each(both) { activity, viewport ->
            val rows =
                activity
                    .root()
                    .all<Card>()
                    .first()
                    .all<ListRow>()
            assertEquals(listOf(56, 56, 72, 56), rows.map { Math.round(it.boundsDp().height()) })
            rows.forEach { KitChecks.near("row left", it.boundsDp().left, 32f) }
            val chevron = checkNotNull(rows[1].chevronView).boundsDp()
            KitChecks.near("chevron width", chevron.width(), 24f)
            KitChecks.near("chevron right", viewport.widthDp - chevron.right, 32f)
            val value = rows[1].all<TextView>().last { it.text == "On" }.boundsDp()
            KitChecks.near("value right edge", chevron.left - value.right, 8f)
            val iconRow = rows[3]
            KitChecks.near("text start", iconRow.titleView.boundsDp().left, 72f)
            KitChecks.near("text start offset", iconRow.dp(iconRow.textStartPx()), 40f)
        }

    @Test
    fun theSwitchRowIs72DpWithA52By32TrackAtTheRightEdge() =
        each(both) { activity, viewport ->
            val rows = activity.root().allSwitchRows()
            assertEquals(2, rows.size)
            rows.forEach { row ->
                KitChecks.height(row, 72)
                val track = checkNotNull(row.switchView).boundsDp()
                KitChecks.near("track width", track.width(), 52f)
                KitChecks.near("track height", track.height(), 32f)
                KitChecks.near("track right", viewport.widthDp - track.right, 32f)
                KitChecks.near("track centred", track.centerY(), row.boundsDp().centerY())
                assertFalse("the track is no target of its own", checkNotNull(row.switchView).isClickable)
            }
        }

    @Test
    fun theWholeSwitchRowIsTheTargetAndTheSummaryNamesTheState() =
        each(both) { activity, _ ->
            val row = activity.root().allSwitchRows().first()
            assertEquals("Off", row.summaryView?.text.toString())
            KitChecks.tapToggles(row, xDp = 4f) // the row's left edge, far from the track
            KitChecks.tapToggles(row, xDp = 150f)
            var changes = 0
            row.onChange = { changes += 1 }
            instrumentation.runOnMainSync { row.performClick() }
            assertEquals("On", row.summaryView?.text.toString())
            assertEquals(1, changes)
        }

    @Test
    fun theMainThreadGoesIdleOnceTheGalleryIsShown() =
        each(listOf(Viewport.REFERENCE)) { _, _ ->
            val idle = CountDownLatch(1)
            instrumentation.waitForIdle { idle.countDown() }
            assertTrue("the main thread never went idle: a view redraws without end", idle.await(10, TimeUnit.SECONDS))
        }

    @Test
    fun everyTargetIsAtLeast48Dp() = each(both) { activity, _ -> KitChecks.targets(activity.root()) }

    @Test
    fun theGapsAreSixteenAndTwentyFourAboveAndEightBelowASectionHeader() =
        each(both) { activity, _ ->
            val bar =
                activity
                    .root()
                    .all<AppBar>()
                    .single()
                    .boundsDp()
            val headers = activity.root().all<SectionHeader>()
            val cards = activity.root().all<Card>()
            KitChecks.near("first block below the bar", headers[0].boundsDp().top - bar.bottom, 16f)
            KitChecks.near("header height", headers[0].boundsDp().height(), 20f)
            KitChecks.near("header to card", cards[0].boundsDp().top - headers[0].boundsDp().bottom, 8f)
            KitChecks.near("card to next header", headers[1].boundsDp().top - cards[0].boundsDp().bottom, 24f)
        }

    @Test
    fun theContentScrollsAndTheBarIsRaisedOnlyOnceContentIsUnderIt() =
        each(listOf(Viewport.SMALL, Viewport.REFERENCE)) { activity, viewport ->
            val frame = activity.root().all<PageFrame>().single()
            val scroll = frame.scroll
            val bar = frame.appBar
            assertEquals("flat at rest", 0f, bar.elevation, 0f)
            val content = scroll.getChildAt(0)
            assertTrue(
                "content ${content.height} px is taller than the area ${scroll.height} px",
                content.height > scroll.height,
            )
            instrumentation.runOnMainSync { scroll.scrollTo(0, content.height) }
            Thread.sleep(500)
            assertTrue("scrolled", scroll.scrollY > 0)
            assertTrue("raised once scrolled", bar.elevation > 0f)
            val last =
                activity
                    .root()
                    .all<Card>()
                    .last()
                    .boundsDp()
            assertTrue(
                "the last card is reachable: ${last.bottom} in ${viewport.heightDp}",
                last.bottom <= viewport.heightDp,
            )
        }

    @Test
    fun atFontScale200TheHeightsAreMinimaAndNothingLeavesTheScreenWidth() =
        each(listOf(Viewport.SMALL_200)) { activity, viewport ->
            KitChecks.atLeastHeight(activity.root().all<AppBar>().single(), 64)
            activity.root().all<ListRow>().forEach {
                KitChecks.atLeastHeight(it, if (it.summaryView != null) 72 else 56)
                assertTrue(
                    "row right edge ${it.boundsDp().right}",
                    it.boundsDp().right <= viewport.widthDp - 32f + 0.6f,
                )
            }
            KitChecks.targets(activity.root())
        }

    /**
     * T1.380's rules (targets 48 dp, neighbours 8 dp apart, margin 16 dp, nothing off screen outside the scroll area,
     * no cut text) on the whole gallery. The one finding allowed is [KitChecks.flushRows]: rows flush inside one card.
     */
    private fun conforms(
        viewport: Viewport,
        subPage: Boolean = false,
    ) {
        val report = harness.inspect(rig.show(viewport, subPage), "kit-gallery", viewport)
        val broken = KitChecks.unallowed(report, viewport)
        assertTrue("T1.380 rules broken: ${report.summary()}", broken.isEmpty())
        assertTrue("too few targets measured: ${report.summary()}", report.targets >= GALLERY_TARGETS)
    }

    @Test
    fun theGalleryConformsAt412x915() = conforms(Viewport.REFERENCE)

    @Test
    fun theGalleryConformsAt360x640() = conforms(Viewport.SMALL)

    @Test
    fun theGalleryConformsAt412x915Font200() = conforms(Viewport.REFERENCE_200)

    @Test
    fun theGalleryConformsAt360x640Font200() = conforms(Viewport.SMALL_200)

    @Test
    fun aSubPageConformsAt412x915() = conforms(Viewport.REFERENCE, subPage = true)

    @Test
    fun aSubPageConformsAt360x640() = conforms(Viewport.SMALL, subPage = true)

    @Test
    fun aSubPageConformsAt412x915Font200() = conforms(Viewport.REFERENCE_200, subPage = true)

    @Test
    fun aSubPageConformsAt360x640Font200() = conforms(Viewport.SMALL_200, subPage = true)

    @Test
    fun theCardsAndBarsDrawTheLightAndTheDarkColourTokens() {
        val target = instrumentation.targetContext
        val night =
            target.createConfigurationContext(
                Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_YES },
            )
        val day = target.createConfigurationContext(Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_NO })
        instrumentation.runOnMainSync {
            assertEquals(TokenColor.PhoneDark.SURFACE.toInt(), KitStyle(night).surface)
            assertEquals(TokenColor.PhoneDark.BACKGROUND.toInt(), KitStyle(night).background)
            assertEquals(TokenColor.Phone.SURFACE.toInt(), KitStyle(day).surface)
            assertEquals(TokenColor.Phone.BACKGROUND.toInt(), KitStyle(day).background)
            val shape = Card(night, KitStyle(night)).background as android.graphics.drawable.GradientDrawable
            assertEquals(TokenColor.PhoneDark.SURFACE.toInt(), shape.color?.defaultColor)
        }
    }

    private companion object {
        /** Three rows with an action, two switch rows and six rows of the long card. */
        const val GALLERY_TARGETS = 11
    }
}
