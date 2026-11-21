// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.coroutines.cancellation.CancellationException

private const val QA_WAIT_S = 10L
private const val QA_WAIT_MS = 10_000L
private const val QA_SETTLE_MS = 300L

/** Preferences whose next marker read throws a [CancellationException] (a cancelled caller), once. */
private class CancelOncePrefs(
    private val inner: SharedPreferences,
) : SharedPreferences by inner {
    var armed = true

    override fun getString(
        key: String?,
        defValue: String?,
    ): String? {
        if (armed) {
            armed = false
            throw CancellationException("qa cancelled")
        }
        return inner.getString(key, defValue)
    }
}

/**
 * QA of T1.23n item 6 (r1): the gaps the Developer's four rows leave. One [EnrolStartupGate] stands for one process.
 * Rows F1 and F2 failed before the T1.23n r1 fix and pass since (the gate is marked after the check).
 */
@RunWith(AndroidJUnit4::class)
class EnrolStartupGateQaInstrumentedTest {
    private val fx = EdgeFixture()

    @After
    fun cleanUp() = fx.cleanUp()

    @Test
    fun theMarkerOfTheAppSharesTheProcessGate() {
        assertSame(EnrolStartupGate.PROCESS, EnrolMarker(fx.prefs).gate)
        assertSame(EnrolStartupGate.PROCESS, EnrolMarker(fx.prefs).gate)
    }

    @Test
    fun aSecondProcessStartChecksAgainOverItsOwnGateAndTheFirstStaysQuiet() {
        val first = EnrolStartupGate()
        val killed1 = fx.created()
        assertTrue(EnrolMarker(fx.prefs).write(killed1.alias))
        assertEquals(EnrolResult.Failed, fx.attempt(gate = first).startupCheck())
        val killed2 = fx.created()
        assertTrue(EnrolMarker(fx.prefs).write(killed2.alias))
        assertNull("same process, second call", fx.attempt(gate = first).startupCheck())
        assertEquals("marker untouched", killed2.alias, EnrolMarker(fx.prefs).read())
        assertTrue("alias untouched", killed2.alias in fx.ours())
        assertEquals("next start", EnrolResult.Failed, fx.attempt(gate = EnrolStartupGate()).startupCheck())
        assertFalse("abandoned at the next start", killed2.alias in fx.ours())
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
    }

    @Test
    fun aMarkerOfTheInstalledAliasGivesStoredOnceThenNull() {
        val gate = EnrolStartupGate()
        val installed = fx.installed()
        assertTrue(EnrolMarker(fx.prefs).write(installed.alias))
        val stored = EnrolResult.Stored(EnrolAttempt.UNKNOWN_DEVICE_ID)
        assertEquals(stored, fx.attempt(gate = gate).startupCheck())
        assertNull(fx.attempt(gate = gate).startupCheck())
        assertEquals("installed alias kept", installed.alias, fx.keys.activeAlias())
    }

    @Test
    fun twoRunsAtOnceAreSerialisedSoTheSecondSendsOnlyAfterTheFirstReturned() {
        val gate = EnrolStartupGate()
        val key = fx.created()
        val other = fx.created()
        fx.port.answer = fx.issuedFor(key)
        val inSend = CountDownLatch(1)
        val release = CountDownLatch(1)
        fx.port.duringSend = {
            inSend.countDown()
            release.await(QA_WAIT_S, TimeUnit.SECONDS)
        }
        var first: EnrolResult? = null
        var second: EnrolResult? = null
        val a = thread { first = fx.attempt(gate = gate).run(fx.payload, key) }
        assertTrue("the first run reached its send", inSend.await(QA_WAIT_S, TimeUnit.SECONDS))
        val b = thread { second = fx.attempt(gate = gate).run(fx.payload, other) }
        b.join(QA_SETTLE_MS)
        assertEquals("sends while the first run is in its send", 1, fx.port.sends)
        assertEquals("the first attempt's marker", key.alias, EnrolMarker(fx.prefs).read())
        release.countDown()
        a.join(QA_WAIT_MS)
        b.join(QA_WAIT_MS)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), first)
        assertTrue("the second run returned", second != null)
    }

    /** F1: a first check that is cancelled has handled nothing; it must not use up the check. */
    @Test
    fun aFirstCheckThatIsCancelledDoesNotUseUpTheCheckOfTheProcess() {
        val gate = EnrolStartupGate()
        val killed = fx.created()
        assertTrue(EnrolMarker(fx.prefs).write(killed.alias))
        val cancelling = CancelOncePrefs(fx.prefs)
        try {
            fx.attempt(markerPrefs = cancelling, gate = gate).startupCheck()
            fail("the cancellation must reach the caller")
        } catch (_: CancellationException) {
            // expected: a cancelled caller sees its cancellation
        }
        assertEquals("the next call handles the marker", EnrolResult.Failed, fx.attempt(gate = gate).startupCheck())
        assertFalse("the killed alias", killed.alias in fx.ours())
    }

    /** F2: a run whose own first check is cancelled abandons its pending key, like a cancelled prepare. */
    @Test
    fun aRunWhoseFirstCheckIsCancelledAbandonsItsPendingKeyAndSendsNothing() {
        val gate = EnrolStartupGate()
        val key = fx.created()
        val cancelling = CancelOncePrefs(fx.prefs)
        try {
            fx.attempt(markerPrefs = cancelling, gate = gate).run(fx.payload, key)
            fail("the cancellation must reach the caller")
        } catch (_: CancellationException) {
            // expected
        }
        assertEquals("sends", 0, fx.port.sends)
        assertFalse("the pending alias of the cancelled run", key.alias in fx.ours())
    }
}
