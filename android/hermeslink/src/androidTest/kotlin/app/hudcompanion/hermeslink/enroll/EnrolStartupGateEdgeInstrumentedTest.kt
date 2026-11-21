// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStoreException
import java.security.ProviderException
import kotlin.coroutines.cancellation.CancellationException

/** Preferences whose first read throws [failure] (a process kill or a cancelled caller), then reads normally. */
private class FailFirstReadPrefs(
    private val inner: SharedPreferences,
    private val failure: Throwable,
) : SharedPreferences by inner {
    private var armed = true

    override fun getString(
        key: String?,
        defValue: String?,
    ): String? {
        if (armed) {
            armed = false
            throw failure
        }
        return inner.getString(key, defValue)
    }
}

/**
 * Failure paths of the start-up gate and the marker rule over the real Keystore and files: what a check that does
 * not return, a cancelled marker clear and a failed token wipe leave behind, and what the next call does about it.
 */
@RunWith(AndroidJUnit4::class)
class EnrolStartupGateEdgeInstrumentedTest {
    private val fx = EdgeFixture()

    @After
    fun cleanUp() = fx.cleanUp()

    @Test
    fun aRunWhoseFirstCheckIsKilledAbandonsItsKeyAndTheNextRunChecksAndSendsAsIfNothingHappened() {
        val gate = EnrolStartupGate()
        val killedBefore = fx.created()
        assertTrue(EnrolMarker(fx.prefs).write(killedBefore.alias))
        val first = fx.created()
        val killing = FailFirstReadPrefs(fx.prefs, EdgeKilled())
        assertThrows(EdgeKilled::class.java) { fx.attempt(markerPrefs = killing, gate = gate).run(fx.payload, first) }
        assertEquals("sends", 0, fx.port.sends)
        assertFalse("pending key of the run whose check died", first.alias in fx.ours())
        assertTrue("the older marker is still unhandled", killedBefore.alias in fx.ours())
        val second = fx.created()
        fx.port.answer = fx.issuedFor(second)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), fx.attempt(gate = gate).run(fx.payload, second))
        assertFalse("the older killed alias, handled by the second run's check", killedBefore.alias in fx.ours())
        assertEquals("sends", 1, fx.port.sends)
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
        assertEquals(second.alias, fx.keys.activeAlias())
    }

    @Test
    fun aStartupCheckWhoseMarkerClearIsCancelledRethrowsKeepsTheMarkerAndTheNextCallClearsIt() {
        val gate = EnrolStartupGate()
        val killed = fx.created()
        assertTrue(EnrolMarker(fx.prefs).write(killed.alias))
        val cancelling = EdgePrefs(fx.prefs) { throw CancellationException(EDGE_PLANTED) }
        assertThrows(CancellationException::class.java) {
            fx.attempt(markerPrefs = cancelling, gate = gate).startupCheck()
        }
        assertEquals("marker kept", killed.alias, EnrolMarker(fx.prefs).read())
        assertEquals("next call", EnrolResult.Failed, fx.attempt(gate = gate).startupCheck())
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
        assertFalse("killed alias", killed.alias in fx.ours())
        assertNull("then quiet", fx.attempt(gate = gate).startupCheck())
    }

    /** T1.376a: the start-up check never wipes the token, so a destroy that would throw is never reached. */
    @Test
    fun aStartupCheckNeverWipesTheTokenAndClearsTheMarker() {
        val killed = fx.created()
        assertTrue(fx.tokens.save(Token(EDGE_OLD_TOKEN)))
        assertTrue(EnrolMarker(fx.prefs).write(killed.alias))
        fx.tokenSealer.destroyThrows = ProviderException(EDGE_PLANTED)
        assertEquals(EnrolResult.Failed, fx.attempt().startupCheck())
        assertFalse("no wipe tried", fx.lines.contains("startup wipe failed"))
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
        assertEquals("the token kept", EDGE_OLD_TOKEN, fx.tokenValue())
        assertFalse("killed alias", killed.alias in fx.ours())
    }

    /** T1.376a: a current trust write that fails once after the commit is finished by the swap's retry at once. */
    @Test
    fun aTrustWriteThatFailsOnceAfterTheCommitIsFinishedByTheRetryAndASecondRunReplacesIt() {
        val gate = EnrolStartupGate()
        val first = fx.created()
        fx.port.answer = fx.issuedFor(first)
        fx.trustSealer.sealThrows = KeyStoreException(EDGE_PLANTED)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), fx.attempt(gate = gate).run(fx.payload, first))
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
        assertEquals(first.alias, fx.keys.activeAlias())
        val second = fx.created()
        fx.port.answer = fx.issuedFor(second)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), fx.attempt(gate = gate).run(fx.payload, second))
        assertNull("marker cleared by the second run", EnrolMarker(fx.prefs).read())
        assertEquals(second.alias, fx.keys.activeAlias())
        assertEquals("only the second identity", setOf(second.alias), fx.ours())
        assertNotEquals("a token is stored", TokenLoad.Missing, fx.tokens.load())
        assertEquals("sends", 2, fx.port.sends)
    }
}
