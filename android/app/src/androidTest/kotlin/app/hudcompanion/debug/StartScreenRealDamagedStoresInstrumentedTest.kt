// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.enroll.EnrollActivity
import app.hudcompanion.hermeslink.enroll.EnrolEntry
import app.hudcompanion.ui.RouterActivity
import app.hudcompanion.ui.ShellActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * QA T1.371 rows D / empty on api36, with NO test starter: the launch router (`RouterActivity`) asks the process's
 * real `EnrolEntry` over the real sealed files of this app. Damaged or absent stores must open the enrolment
 * screen: not a crash, not Home.
 */
class StartScreenRealDamagedStoresInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val dir = File(target.filesDir, "identity")
    private val opened = mutableListOf<Activity>()
    private val monitors = mutableListOf<Instrumentation.ActivityMonitor>()

    @Before
    fun real() {
        EnrolStarter.testStarter = null
        dir.mkdirs()
    }

    @After
    fun tearDown() {
        opened.forEach { instrumentation.runOnMainSync { it.finish() } }
        monitors.forEach { instrumentation.removeMonitor(it) }
        File(dir, "token.bin").delete()
        File(dir, "trust.bin").delete()
    }

    private fun launcherSlot(what: String) {
        val enrol = instrumentation.addMonitor(EnrollActivity::class.java.name, null, false)
        val proto = instrumentation.addMonitor(ShellActivity::class.java.name, null, false)
        monitors += listOf(enrol, proto)
        assertFalse("$what: precondition, the real owner says not enrolled", EnrolEntry.get(target).enrolled())
        val start = Intent(target, RouterActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        opened += instrumentation.startActivitySync(start)
        opened += checkNotNull(enrol.waitForActivityWithTimeout(WAIT_MS)) { "$what: the enrolment screen never opened" }
        assertEquals("$what: Home opened", 0, proto.hits)
    }

    @Test
    fun nothingStored_opensEnrolment() = launcherSlot("empty")

    @Test
    fun garbageInBothFiles_opensEnrolment() {
        File(dir, "token.bin").writeBytes(ByteArray(GARBAGE) { it.toByte() })
        File(dir, "trust.bin").writeBytes(ByteArray(GARBAGE) { (it * 3).toByte() })
        launcherSlot("garbage")
    }

    @Test
    fun emptyFiles_openEnrolment() {
        File(dir, "token.bin").writeBytes(ByteArray(0))
        File(dir, "trust.bin").writeBytes(ByteArray(0))
        launcherSlot("zero-length")
    }

    @Test
    fun aLoneTokenFile_opensEnrolment() {
        File(dir, "token.bin").writeBytes(ByteArray(GARBAGE) { 1 })
        launcherSlot("lone token file")
    }

    private companion object {
        const val WAIT_MS = 10_000L
        const val GARBAGE = 64
    }
}
