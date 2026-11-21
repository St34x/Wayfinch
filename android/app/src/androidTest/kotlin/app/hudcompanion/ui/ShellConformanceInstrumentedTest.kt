// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.content.res.Configuration
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Finding
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * T1.382b DoD-UI: every tab of the shell measured by the T1.380 harness (UX-APP-103 / UX-APP-113: 48 dp targets, 8 dp
 * gaps, 16 dp margins, nothing off screen or clipped) at 412 x 915 and at 360 x 640 with font 200 %, in the light and
 * the dark theme, with one screenshot each (`T1380SHOT t1382b-<tab>-<theme>-<viewport>` lines in logcat). The four bar
 * cells are the one exception, by spec (PS-20: equal cells across the whole width, the whole cell the target): they
 * touch each other and the window edges, so the page is measured without them and the cells are held to the target
 * size, the screen and to their gaps from the page's own targets. The Home tab is held to [ShellRig.homeUnallowed]
 * (the half-row glasses tile leaves the end half of its row empty, PS-21 7.2), every tab to the kit's flush rows of
 * one card ([ShellRig.unallowed] of the activity: e.g. the rows of the debug-only Settings section). Every tab is
 * inspected before the test fails, so a red run still brings all screenshots.
 */
class ShellConformanceInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val harness = ScreenConformance()
    private val nightBefore = display.shell("cmd uimode night").trim()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @After
    fun backToTheNightModeOfBefore() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun everyTab(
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
            PageStack.TABS.mapIndexed { i, tab ->
                rig.tapTab(activity, i)
                val report = harness.inspect(activity, "t1382b-${tab.name.lowercase()}-$theme", viewport, logcat = true)
                val wrong =
                    if (tab == PageId.HOME) {
                        rig.homeUnallowed(activity, report, viewport)
                    } else {
                        rig.unallowed(activity, report, viewport)
                    }
                report.label to wrong
            }
        assertEquals(found.toString(), emptyList<Finding>(), found.flatMap { it.second })
    }

    @Test
    fun everyTabConformsAt412x915Light() = everyTab(Viewport.REFERENCE, dark = false)

    @Test
    fun everyTabConformsAt412x915Dark() = everyTab(Viewport.REFERENCE, dark = true)

    @Test
    fun everyTabConformsAt360x640Font200Light() = everyTab(Viewport.SMALL_200, dark = false)

    @Test
    fun everyTabConformsAt360x640Font200Dark() = everyTab(Viewport.SMALL_200, dark = true)

    private companion object {
        const val NIGHT_MS = 2_000L
    }
}
