// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStoreException
import java.security.ProviderException

/**
 * A marker kept by one [EnrolAttempt.run] and the next run in the same process (T1.23n SEC r2 S-1, REV N1/N4): the
 * next run handles it with the full start-up check before its own write, and sends nothing while it stays.
 */
@RunWith(AndroidJUnit4::class)
class EnrolKeptMarkerInstrumentedTest {
    private val fx = EdgeFixture()

    @After
    fun cleanUp() = fx.cleanUp()

    /** T1.376a (replaces S-1 row 1): an unfinished swap is replaced by the next run's commit, which finishes. */
    @Test
    fun anUnfinishedSwapIsReplacedByTheNextRunsCommitWhichFinishes() {
        val attempt = fx.attempt()
        val first = fx.created()
        fx.port.answer = fx.issuedFor(first)
        fx.trustSealer.beforeSeal = { fx.trustSealer.sealThrows = KeyStoreException(EDGE_PLANTED) }
        assertEquals(EnrolResult.Failed, attempt.run(fx.payload, first))
        assertEquals("the record names the first key", first.alias, fx.prefs.getString("swap_alias", null))
        fx.trustSealer.beforeSeal = {}
        fx.trustSealer.sealThrows = null
        val second = fx.created()
        fx.port.answer = fx.issuedFor(second)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), attempt.run(fx.payload, second))
        assertEquals("requests", 2, fx.port.sends)
        assertEquals("only the second identity", setOf(second.alias), fx.ours())
        assertEquals(second.alias, fx.keys.activeAlias())
        assertNull("record cleared", fx.prefs.getString("swap_alias", null))
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
    }

    /** S-1 row 2: a success whose marker clear failed keeps its active alias and token through a refused run. */
    @Test
    fun aSuccessWhoseMarkerClearFailedKeepsItsAliasAndTokenThroughARefusedNextRun() {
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
        assertEquals("marker kept after the failed clear", first.alias, EnrolMarker(fx.prefs).read())
        fx.port.duringSend = {}
        val second = fx.created()
        fx.port.answer = EnrolOutcome.Answered(EnrolAnswer.of(REFUSED, EnrolAnswerBody { "{}".toByteArray() }, fx.log))
        assertEquals("refused", EnrolResult.Failed, attempt.run(fx.payload, second))
        assertEquals("requests", 2, fx.port.sends)
        assertEquals("the active alias kept", first.alias, fx.keys.activeAlias())
        assertTrue("the live key kept", first.alias in fx.ours())
        assertNotEquals("the token kept", TokenLoad.Missing, fx.tokens.load())
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
        assertFalse("the second pending alias", second.alias in fx.ours())
    }

    private companion object {
        const val REFUSED = 403
    }
}
