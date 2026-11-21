// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * T1.246: the About screen is the one needed to diagnose a build, so a log ring that cannot be written must not close
 * it. The unit tests cover `LogRing.tryAppend`; these two run the real activity on a device.
 */
class AboutLogRingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val ring = File(target.filesDir, RING_FILE)

    @Test
    fun aboutOpensAndSaysSoWhenTheLogRingCannotBeReplaced() {
        ring.deleteRecursively()
        assertTrue("could not block the ring path", ring.mkdir())
        File(ring, "keep").writeText("x")
        try {
            val shown = openAbout()
            val label = target.getString(R.string.about_log_ring)
            val failed = target.getString(R.string.about_log_ring_failed)
            assertTrue("a '$label' row saying '$failed' among $shown", "$label\n$failed" in shown)
            val apkLabel = target.getString(R.string.about_apk_sha256)
            assertEquals("the identity rows are still there", 1, shown.count { it.startsWith("$apkLabel\n") })
        } finally {
            ring.deleteRecursively()
        }
    }

    @Test
    fun aboutLogsTheVisitAndShowsNoRingRowWhenTheRingIsWritable() {
        ring.deleteRecursively()
        try {
            val shown = openAbout()
            val label = target.getString(R.string.about_log_ring)
            assertEquals("no log ring row among $shown", 0, shown.count { it.startsWith("$label\n") })
            assertTrue("the visit is in the ring", LogRing(ring).events().any { it.kind == LogEvent.Kind.ABOUT_OPEN })
        } finally {
            ring.deleteRecursively()
        }
    }

    /** Starts the About screen, returns the text of every row on it and finishes it. */
    private fun openAbout(): List<String> {
        val intent = Intent(target, AboutActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        try {
            val shown = mutableListOf<String>()
            instrumentation.runOnMainSync { shown += texts(activity.window.decorView) }
            return shown
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun texts(view: View): List<String> =
        when (view) {
            is TextView -> listOf(view.text.toString())
            is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
            else -> emptyList()
        }
}
