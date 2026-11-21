// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.identity.TokenLoad
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStoreException
import java.security.ProviderException
import kotlin.coroutines.cancellation.CancellationException

/** The in-flight marker of [EnrolAttempt.run] around the result handling (T1.23n, T1.23e r2 follow-ups). */
@RunWith(AndroidJUnit4::class)
class EnrolRunMarkerInstrumentedTest {
    private val fx = EdgeFixture()

    @After
    fun cleanUp() = fx.cleanUp()

    /**
     * T1.376a (replaces T1.23n item 1, no token wipe any more): a current trust write that keeps failing after the
     * commit leaves the swap record; the marker is cleared; the next start finishes the NEW identity without a resend.
     */
    @Test
    fun aRunWhoseTrustWriteKeepsFailingAfterTheCommitKeepsTheRecordAndTheNextStartFinishesIt() {
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        fx.trustSealer.beforeSeal = { fx.trustSealer.sealThrows = KeyStoreException(EDGE_PLANTED) }
        assertEquals(EnrolResult.Failed, fx.attempt().run(fx.payload, key))
        assertTrue(fx.lines.contains("identity swap step=trust failed"))
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
        assertEquals("the swap record kept", key.alias, fx.prefs.getString("swap_alias", null))
        assertTrue("the pending alias kept for the swap", key.alias in fx.ours())
        fx.trustSealer.beforeSeal = {}
        fx.trustSealer.sealThrows = null
        assertNull("no marker at the next start", fx.attempt().startupCheck())
        assertEquals("the new identity", key.alias, fx.keys.activeAlias())
        assertEquals("the new token", EDGE_NEW_TOKEN, fx.tokenValue())
        assertNull("the record cleared", fx.prefs.getString("swap_alias", null))
        assertEquals("requests", 1, fx.port.sends)
    }

    /** Item 2: a marker write that throws a cancellation abandons the pending alias and sends nothing. */
    @Test
    fun aCancelledMarkerWriteIsRethrownSendsNothingAndAbandonsThePendingAlias() {
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        val cancelling = EdgePrefs(fx.prefs) { throw CancellationException(EDGE_PLANTED) }
        assertThrows(CancellationException::class.java) { fx.attempt(markerPrefs = cancelling).run(fx.payload, key) }
        assertEquals("requests", 0, fx.port.sends)
        assertFalse("the pending alias", key.alias in fx.ours())
        assertNull("no marker", EnrolMarker(fx.prefs).read())
    }
}
