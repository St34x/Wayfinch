// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.identity.TokenLoad
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val WAIT_S = 10L
private const val WAIT_MS = 10_000L
private const val SETTLE_MS = 300L

/** Runs of one process after the S-1 guard: two clean runs, and a run that starts while another is in its send. */
@RunWith(AndroidJUnit4::class)
class EnrolKeptMarkerRunsInstrumentedTest {
    private val fx = EdgeFixture()

    @After
    fun cleanUp() = fx.cleanUp()

    @Test
    fun twoRunsInOneProcessEachSendOnceAndLeaveNoMarker() {
        val attempt = fx.attempt()
        val first = fx.created()
        fx.port.answer = fx.issuedFor(first)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), attempt.run(fx.payload, first))
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
        val second = fx.created()
        fx.port.answer = fx.issuedFor(second)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), attempt.run(fx.payload, second))
        assertEquals("requests", 2, fx.port.sends)
        assertEquals("the second identity", second.alias, fx.keys.activeAlias())
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
        assertNull("no start-up work left", attempt.startupCheck())
    }

    @Test
    fun aRunStartedDuringAnotherRunsSendWaitsAndNeverReadsItsMarkerAsKept() {
        val gate = EnrolStartupGate()
        val a = fx.created()
        val b = fx.created()
        fx.port.answer = fx.issuedFor(b)
        val inSend = CountDownLatch(1)
        val release = CountDownLatch(1)
        fx.port.duringSend = {
            inSend.countDown()
            release.await(WAIT_S, TimeUnit.SECONDS)
            fx.port.duringSend = {}
        }
        var first: EnrolResult? = null
        var second: EnrolResult? = null
        val ta = thread { first = fx.attempt(gate = gate).run(fx.payload, a) }
        assertTrue("the first run reached its send", inSend.await(WAIT_S, TimeUnit.SECONDS))
        val tb = thread { second = fx.attempt(gate = gate).run(fx.payload, b) }
        tb.join(SETTLE_MS)
        assertEquals("the first attempt's marker", a.alias, EnrolMarker(fx.prefs).read())
        assertTrue("the first attempt's key", a.alias in fx.ours())
        assertEquals("one send while the first is in it", 1, fx.port.sends)
        release.countDown()
        ta.join(WAIT_MS)
        tb.join(WAIT_MS)
        assertEquals("the first run, whose answer is for the other key", EnrolResult.Failed, first)
        assertEquals("the second run", EnrolResult.Stored(EDGE_DEVICE_ID), second)
        assertEquals("requests", 2, fx.port.sends)
        assertEquals("the second identity", b.alias, fx.keys.activeAlias())
        assertNotEquals("the second token", TokenLoad.Missing, fx.tokens.load())
        assertFalse("the first pending alias", a.alias in fx.ours())
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
    }
}
