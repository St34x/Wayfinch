// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T1.456 (Q23) on a device: the About screen is readable and has no step button. WRITTEN AND COMPILED ONLY: it has not
 * been run (R12: no emulator suite before the operator's device test). It uses the real screen (the real
 * [AboutActivity], real insets, real padding), not a model: (1) nothing is under the status bar, (2) text and buttons
 * are 16 dp from both edges, (3) the last element is fully reachable above the navigation bar after scrolling to the
 * end, (4) the only button is "Export logs" (SET-1: the Open prototype button and the old live-state, step and
 * not-tested texts are gone).
 */
class DiagnosticScreenInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val density = target.resources.displayMetrics.density

    private fun open(check: (AboutActivity, View) -> Unit) {
        val intent = Intent(target, AboutActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as AboutActivity
        try {
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync { check(activity, activity.window.decorView) }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun all(view: View): List<View> {
        val group = view as? ViewGroup ?: return listOf(view)
        return listOf(view) + (0 until group.childCount).flatMap { all(group.getChildAt(it)) }
    }

    private fun View.screenRect(): IntArray = IntArray(2).also { getLocationOnScreen(it) }

    @Test
    fun nothingIsUnderTheStatusBarAndTheSidesAreSixteenDp() =
        open { _, decor ->
            val bars = decor.rootWindowInsets.getInsets(WindowInsets.Type.systemBars())
            val side = (DiagnosticLayout.SIDE_DP * density).toInt()
            val shown = all(decor).filter { it is TextView && it.isShown && it.width > 0 }
            assertTrue("the screen shows text", shown.isNotEmpty())
            shown.forEach { v ->
                val at = v.screenRect()
                assertTrue("${(v as TextView).text} starts below the status bar", at[1] >= bars.top)
            }
            all(decor).filterIsInstance<Button>().forEach { b ->
                val at = b.screenRect()
                val right = at[0] + b.width
                assertTrue("button ${b.text} is 16 dp from the left edge", at[0] >= bars.left + side - 1)
                assertTrue("button ${b.text} right edge is 16 dp in", right <= decor.width - bars.right - side + 1)
            }
        }

    @Test
    fun theLastElementIsReachableAboveTheNavigationBar() =
        open { _, decor ->
            val bars = decor.rootWindowInsets.getInsets(WindowInsets.Type.systemBars())
            val scroll = all(decor).filterIsInstance<ScrollView>().first()
            scroll.scrollTo(0, scroll.getChildAt(0).height)
            val last = all(decor).filterIsInstance<Button>().last()
            val bottom = last.screenRect()[1] + last.height
            assertTrue("last button ends above the navigation bar ($bottom)", bottom <= decor.height - bars.bottom)
        }

    @Test
    fun theOnlyButtonIsExportLogs() =
        open { _, decor ->
            val labels = all(decor).filterIsInstance<Button>().map { it.text.toString() }
            assertEquals(listOf(target.getString(R.string.about_export_logs)), labels)
        }
}
