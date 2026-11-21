// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conformance

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.debug.AboutActivity
import app.hudcompanion.shell.ScreenCapture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * T1.380: the harness on a real screen. The host is the About activity with its content replaced by a screen of
 * [PlantedScreens]: the clean one must come out green at every viewport (so the red results below mean something) and
 * each broken one must come out red with the rule it breaks and the planted view named.
 */
class ScreenConformancePlantedInstrumentedTest {
    @get:Rule val display = DisplayRig()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val harness = ScreenConformance()
    private var host: Activity? = null

    @Before
    fun allowShots() {
        ScreenCapture.setAllowed(target, true) // evidence only: the screens apply FLAG_SECURE otherwise
    }

    @After
    fun tearDown() {
        closeHost()
        ScreenCapture.setAllowed(target, false)
    }

    private fun closeHost() {
        host?.let { open -> instrumentation.runOnMainSync { open.finish() } }
        host = null
    }

    private fun show(
        viewport: Viewport,
        build: (PlantedScreens) -> View,
    ): Report {
        display.apply(viewport)
        val intent = Intent(target, AboutActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent).also { host = it }
        instrumentation.runOnMainSync { activity.setContentView(build(PlantedScreens(activity))) }
        return harness.inspect(activity, "planted", viewport)
    }

    @Test
    fun theCleanScreenPassesAtEveryViewportAndFontScale() {
        Viewport.ALL.forEach { viewport ->
            val report = show(viewport) { it.clean() }
            report.assertConforms()
            assertEquals("2 buttons", 2, report.targets)
            closeHost()
        }
    }

    @Test
    fun aButton40dpHighFailsAndIsNamed() {
        val report = show(Viewport.REFERENCE) { it.shortButton() }
        val found = report.findings.single { it.rule == ConformanceRule.TARGET_SIZE }
        assertTrue(found.toString(), "Small" in found.subject && "40" in found.detail)
        assertEquals(setOf(ConformanceRule.TARGET_SIZE), report.findings.map { it.rule }.toSet())
        assertTrue("assertConforms stayed green", runCatching { report.assertConforms() }.isFailure)
    }

    @Test
    fun twoButtonsGluedTogetherFail() {
        val report = show(Viewport.SMALL) { it.twoButtons(gapDp = 0) }
        val found = report.findings.single { it.rule == ConformanceRule.NEIGHBOUR_GAP }
        assertTrue(found.toString(), "First" in found.subject && "Second" in found.subject)
        assertTrue(found.toString(), found.detail.startsWith("0 dp apart"))
    }

    @Test
    fun twoButtons4dpApartFailAndExactly8dpPass() {
        assertTrue(show(Viewport.REFERENCE) { it.twoButtons(gapDp = 4) }.has(ConformanceRule.NEIGHBOUR_GAP))
        closeHost()
        show(Viewport.REFERENCE) { it.twoButtons(gapDp = PlantedScreens.GAP_DP) }.assertConforms()
    }

    @Test
    fun aMarginOf24dpAndOf8dpFail() {
        val wide = show(Viewport.REFERENCE) { it.padded(paddingDp = 24) }
        assertEquals(
            setOf("left edge", "right edge"),
            wide.findings
                .filter {
                    it.rule == ConformanceRule.MARGIN
                }.map { it.subject }
                .toSet(),
        )
        closeHost()
        assertTrue(show(Viewport.SMALL) { it.padded(paddingDp = 8) }.has(ConformanceRule.MARGIN))
    }

    @Test
    fun contentBelowTheWindowFailsUnlessItScrolls() {
        val plain = show(Viewport.SMALL) { it.longList(count = LONG, scrolling = false) }
        assertTrue(plain.summary(), plain.has(ConformanceRule.OFF_SCREEN))
        closeHost()
        val scrolling = show(Viewport.SMALL) { it.longList(count = LONG, scrolling = true) }
        assertEquals(scrolling.summary(), emptyList<Finding>(), scrolling.findings)
    }

    @Test
    fun aTextCutByItsViewFails() {
        val report = show(Viewport.REFERENCE) { it.cutText() }
        assertTrue(report.summary(), report.has(ConformanceRule.TEXT_CUT))
    }

    @Test
    fun aScreenNotAtTheViewportAskedForIsRefused() {
        display.apply(Viewport.REFERENCE)
        val intent = Intent(target, AboutActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent).also { host = it }
        val refused = runCatching { harness.inspect(activity, "planted", Viewport.SMALL) }.exceptionOrNull()
        assertTrue("accepted a 412 dp window as 360 dp: $refused", refused is IllegalStateException)
    }

    @Test
    fun theScreenshotIsAPngOfTheViewportAndNotBlank() {
        val viewport = Viewport.SMALL_200
        val report = show(viewport) { it.clean() }
        val pixels = checkNotNull(BitmapFactory.decodeFile(report.shot.path)) { "not a PNG: ${report.shot}" }
        assertEquals("width in px", viewport.widthDp * 2, pixels.width)
        assertEquals("height in px", viewport.heightDp * 2, pixels.height)
        val colours =
            (0 until pixels.width step 7).flatMap { x ->
                (0 until pixels.height step 7).map { y -> pixels.getPixel(x, y) }
            }
        assertTrue("a one-colour screenshot (FLAG_SECURE?)", colours.toSet().size > 2)
    }

    private companion object {
        const val LONG = 12
    }
}
