// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStoreException
import java.security.ProviderException
import kotlin.coroutines.cancellation.CancellationException

/** Preferences that count reads; one read (counted from now) or every read throws. */
internal class FailingReadPrefs(
    private val inner: SharedPreferences,
) : SharedPreferences by inner {
    var reads = 0
    var always: Throwable? = null
    private var failAt = -1
    private var failure: Throwable? = null

    fun failOnRead(
        n: Int,
        t: Throwable,
    ) {
        failAt = reads + n
        failure = t
    }

    override fun getString(
        key: String?,
        defValue: String?,
    ): String? {
        reads++
        always?.let { throw it }
        if (reads == failAt) failure?.let { throw it }
        return inner.getString(key, defValue)
    }
}

/**
 * A marker kept by a run, then the next run in the same process (S-1 edges the two rows of
 * [EnrolKeptMarkerInstrumentedTest] leave): an unreadable marker, a check that throws, a kept marker that the full
 * check can or cannot clear.
 */
@RunWith(AndroidJUnit4::class)
class EnrolKeptMarkerEdgeInstrumentedTest {
    private val fx = EdgeFixture()

    @After
    fun cleanUp() = fx.cleanUp()

    @Test
    fun anUnreadableMarkerSendsNothingKeepsTheTokenAndTheNextRunSendsOnceItReads() {
        val prefs = FailingReadPrefs(fx.prefs).apply { always = IllegalStateException(EDGE_PLANTED) }
        val attempt = fx.attempt(markerPrefs = prefs)
        check(fx.tokens.save(Token(EDGE_OLD_TOKEN))) { "old token" }
        val first = fx.created()
        fx.port.answer = fx.issuedFor(first)
        assertEquals("unreadable is not absent", EnrolResult.Failed, attempt.run(fx.payload, first))
        assertEquals("nothing sent", 0, fx.port.sends)
        assertFalse("the pending alias", first.alias in fx.ours())
        assertEquals("fail closed, the token kept (T1.376a)", EDGE_OLD_TOKEN, fx.tokenValue())
        assertTrue("logged", fx.lines.any { "enrol_marker kept not sent" in it })
        assertFalse("no message in the log", fx.lines.any { EDGE_PLANTED in it })
        prefs.always = null
        val second = fx.created()
        fx.port.answer = fx.issuedFor(second)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), attempt.run(fx.payload, second))
        assertEquals("requests", 1, fx.port.sends)
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
    }

    @Test
    fun aCancelledCheckOfAKeptMarkerAbandonsThePendingKeyKeepsTheMarkerAndTheNextRunHandlesIt() {
        interruptedCheck(CancellationException("qa cancelled"))
    }

    @Test
    fun aKilledCheckOfAKeptMarkerAbandonsThePendingKeyKeepsTheMarkerAndTheNextRunHandlesIt() {
        interruptedCheck(EdgeKilled())
    }

    @Test
    fun aKeptMarkerOfAKilledAttemptThatTheNextCheckClearsDoesNotBlockTheNextGoodRun() {
        val attempt = fx.attempt()
        val first = keepMarkerByKill(attempt)
        val second = fx.created()
        fx.port.answer = fx.issuedFor(second)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), attempt.run(fx.payload, second))
        assertEquals("requests", 2, fx.port.sends)
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
        assertEquals("the second identity", second.alias, fx.keys.activeAlias())
        assertNotEquals("the new token", TokenLoad.Missing, fx.tokens.load())
        assertFalse("the failed first alias", first.alias in fx.ours())
    }

    @Test
    fun aKeptMarkerOfASuccessThatTheNextCheckClearsDoesNotBlockTheNextGoodRun() {
        var failClear = false
        val markerPrefs =
            EdgePrefs(fx.prefs) {
                if (failClear) {
                    failClear = false
                    error(EDGE_PLANTED)
                }
            }
        val attempt = fx.attempt(markerPrefs = markerPrefs)
        val first = fx.created()
        fx.port.answer = fx.issuedFor(first)
        fx.port.duringSend = { failClear = true }
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), attempt.run(fx.payload, first))
        assertEquals("marker kept", first.alias, EnrolMarker(fx.prefs).read())
        fx.port.duringSend = {}
        val second = fx.created()
        fx.port.answer = fx.issuedFor(second)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), attempt.run(fx.payload, second))
        assertEquals("requests", 2, fx.port.sends)
        assertEquals("the second identity", second.alias, fx.keys.activeAlias())
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
    }

    @Test
    fun aMarkerThatCannotBeClearedKeepsTheLiveIdentityThroughEveryRefusedRunUntilItClears() {
        var blockClear = false
        val attempt = fx.attempt(markerPrefs = EdgePrefs(fx.prefs) { if (blockClear) error(EDGE_PLANTED) })
        val first = fx.created()
        fx.port.answer = fx.issuedFor(first)
        fx.port.duringSend = { blockClear = true }
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), attempt.run(fx.payload, first))
        repeat(2) {
            val refused = fx.created()
            assertEquals("refused", EnrolResult.Failed, attempt.run(fx.payload, refused))
            assertEquals("nothing sent", 1, fx.port.sends)
            assertFalse("the pending alias", refused.alias in fx.ours())
            assertEquals("the live alias", first.alias, fx.keys.activeAlias())
            assertTrue("the live key", first.alias in fx.ours())
            assertNotEquals("the token", TokenLoad.Missing, fx.tokens.load())
            assertEquals("the marker", first.alias, EnrolMarker(fx.prefs).read())
        }
        blockClear = false
        fx.port.duringSend = {}
        val last = fx.created()
        fx.port.answer = fx.issuedFor(last)
        assertEquals("a sticky refusal", EnrolResult.Stored(EDGE_DEVICE_ID), attempt.run(fx.payload, last))
        assertEquals("requests", 2, fx.port.sends)
        assertEquals(last.alias, fx.keys.activeAlias())
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
    }

    /** T1.376a: the swap overwrites the old token, never destroys it first: a throwing destroy is never reached. */
    @Test
    fun aTokenKeyDestroyThatWouldThrowIsNeverReachedAndTheRunStores() {
        val attempt = fx.attempt()
        check(fx.tokens.save(Token(EDGE_OLD_TOKEN))) { "old token" }
        val first = fx.created()
        fx.port.answer = fx.issuedFor(first)
        fx.tokenSealer.destroyThrows = IllegalStateException(EDGE_PLANTED)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), attempt.run(fx.payload, first))
        assertFalse("no throw", fx.lines.any { "IllegalStateException" in it })
        assertEquals("the new token", EDGE_NEW_TOKEN, fx.tokenValue())
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
        assertEquals("the new identity", first.alias, fx.keys.activeAlias())
        // still armed = never reached; disarmed here, else the fixture's own wipe in cleanUp() throws it
        assertNotNull("the destroy was never reached", fx.tokenSealer.destroyThrows)
        fx.tokenSealer.destroyThrows = null
    }

    /** A first run killed during its wait keeps its marker (T1.376a: no failed wipe can keep one any more). */
    private fun keepMarkerByKill(attempt: EnrolAttempt): EnrolmentKey {
        val first = fx.created()
        fx.port.answer = fx.issuedFor(first)
        fx.port.duringSend = { throw EdgeKilled() }
        assertThrows(EdgeKilled::class.java) { attempt.run(fx.payload, first) }
        fx.port.duringSend = {}
        assertEquals("marker kept after the kill", first.alias, EnrolMarker(fx.prefs).read())
        return first
    }

    /** The full check of a kept marker throws at its marker read: the run abandons its key, sends nothing, rethrows. */
    private fun interruptedCheck(failure: Throwable) {
        val prefs = FailingReadPrefs(fx.prefs)
        val attempt = fx.attempt(markerPrefs = prefs)
        val first = keepMarkerByKill(attempt)
        val second = fx.created()
        fx.port.answer = fx.issuedFor(second)
        prefs.failOnRead(2, failure)
        assertSame("reaches the caller", failure, runCatching { attempt.run(fx.payload, second) }.exceptionOrNull())
        assertEquals("nothing sent", 1, fx.port.sends)
        assertFalse("the pending alias of the interrupted run", second.alias in fx.ours())
        assertEquals("the kept marker", first.alias, EnrolMarker(fx.prefs).read())
        val third = fx.created()
        fx.port.answer = fx.issuedFor(third)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), attempt.run(fx.payload, third))
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
    }
}
