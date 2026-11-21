// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.view.View
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.kit.all
import app.hudcompanion.shell.kit.ListRow
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * SHELL-CONF, the proof before any rig rule: at 360 x 640 dp with font 200 % the Settings page, scrolled to its
 * end, shows its last row whole above the bottom bar. One shot before and one after the scroll
 * (`T1380SHOT t1382b-settings-<theme>-scroll-<before|after>` lines in logcat) and the bounds of the last row and of the
 * bar in the log line `SHELLCONF`.
 */
class ShellConformanceScrollProofInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val harness = ScreenConformance()
    private val nightBefore = display.shell("cmd uimode night").trim()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @After
    fun backToTheNightModeOfBefore() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun top(view: View): Int = IntArray(2).also { view.getLocationOnScreen(it) }[1]

    private fun settingsEnd(dark: Boolean) {
        display.shell("cmd uimode night ${if (dark) "yes" else "no"}")
        Thread.sleep(NIGHT_MS)
        val activity = rig.show(Viewport.SMALL_200)
        val theme = if (dark) "dark" else "light"
        rig.tapTab(activity, PageStack.TABS.indexOf(PageId.SETTINGS))
        harness.shoot("t1382b-settings-$theme-scroll-before", logcat = true)
        val scroll = rig.page(activity).scroll
        val before = rig.onMain { scroll.canScrollVertically(1) }
        rig.onMain { scroll.fullScroll(View.FOCUS_DOWN) }
        rig.settle()
        rig.onMain { scroll.scrollBy(0, scroll.height) }
        rig.settle()
        harness.shoot("t1382b-settings-$theme-scroll-after", logcat = true)
        val density = activity.resources.displayMetrics.density
        val end = rig.onMain { scroll.canScrollVertically(1) }
        val rows = rig.onMain { rig.page(activity).all<ListRow>().filter { it.isShown } }
        val last = rows.last()
        val lastBottom = rig.onMain { top(last) + last.height }
        val barTop = rig.onMain { top(rig.bar(activity)) }
        println(
            "SHELLCONF $theme canScrollBefore=$before canScrollAfter=$end rows=${rows.size} " +
                "lastRowBottomPx=$lastBottom barTopPx=$barTop " +
                "lastRowBottomDp=${lastBottom / density} barTopDp=${barTop / density} " +
                "gapDp=${(barTop - lastBottom) / density}",
        )
        assertTrue("the Settings page still scrolls down after the scroll to its end", !end)
        assertTrue("last row bottom $lastBottom px is below the bar top $barTop px", lastBottom <= barTop)
    }

    @Test
    fun settingsLastRowAboveTheBarAfterTheScrollLight() = settingsEnd(dark = false)

    @Test
    fun settingsLastRowAboveTheBarAfterTheScrollDark() = settingsEnd(dark = true)

    private companion object {
        const val NIGHT_MS = 2_000L
    }
}
