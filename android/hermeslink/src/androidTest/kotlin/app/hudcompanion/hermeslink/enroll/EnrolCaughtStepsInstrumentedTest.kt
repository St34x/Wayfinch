// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.identity.DeviceKeys
import app.hudcompanion.hermeslink.identity.IdentityEntries
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.KeyLevelPolicy
import app.hudcompanion.hermeslink.identity.KeystoreEntries
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.cert.Certificate

/** Keystore entries whose certificate read (the read `DeviceKeys.abandon` makes) throws. */
private class UnreadableCertEntries : IdentityEntries by KeystoreEntries() {
    override fun certificate(alias: String): Certificate? = error(EDGE_PLANTED)
}

/**
 * T1.23e r2 follow-up item 4 (REV r2 nit): the marker write, the marker clear and `abandon` of [EnrolAttempt.run]
 * are each under `caught`: a throw there is one type-name line and never escapes `run`.
 */
@RunWith(AndroidJUnit4::class)
class EnrolCaughtStepsInstrumentedTest {
    private val fx = EdgeFixture()

    @After
    fun cleanUp() = fx.cleanUp()

    @Test
    fun aMarkerWriteThatThrowsSecurityExceptionGivesNotUsableNoSendAndTheAliasGone() {
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        val throwing = EdgePrefs(fx.prefs) { throw SecurityException(EDGE_PLANTED) }
        assertEquals(EnrolResult.NotUsable, fx.attempt(markerPrefs = throwing).run(fx.payload, key))
        assertEquals("requests", 0, fx.port.sends)
        assertEquals("the attempt's alias gone", emptySet<String>(), fx.ours())
        val typeLines = fx.lines.filter { "SecurityException" in it }
        assertEquals(listOf("enrol marker_write failed error=SecurityException"), typeLines)
    }

    @Test
    fun aMarkerClearThatThrowsAfterASuccessGivesStoredAndNothingEscapes() {
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        var commits = 0
        val flaky = EdgePrefs(fx.prefs) { if (++commits == 2) throw SecurityException(EDGE_PLANTED) }
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), fx.attempt(markerPrefs = flaky).run(fx.payload, key))
        assertTrue(fx.lines.contains("enrol marker_clear failed error=SecurityException"))
        assertEquals("the marker stays", key.alias, EnrolMarker(fx.prefs).read())
    }

    @Test
    fun anAbandonThatThrowsGivesFailedAndNothingEscapesRun() {
        val key = fx.created()
        fx.port.duringSend = { throw IllegalArgumentException(EDGE_PLANTED) }
        val keys = DeviceKeys(KeyLevelPolicy { true }, IdentityLog { fx.lines += it }, UnreadableCertEntries())
        val stores =
            EnrolStores(
                keys,
                fx.tokens,
                fx.trust,
                RevokeWiring(
                    fx.prefs,
                    fx.tokens,
                    RevocationLog {
                    },
                ),
                MemoryStaged(),
                MemorySwapRecord(),
            )
        val attempt = EnrolAttempt(fx.port, stores, EnrolMarker(fx.prefs, EnrolStartupGate()), fx.log)
        assertEquals(EnrolResult.Failed, attempt.run(fx.payload, key))
        val abandonLine = "enrol abandon failed error=IllegalStateException"
        assertTrue("the abandon line in ${fx.lines}", fx.lines.contains(abandonLine))
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
        assertTrue("no message logged", fx.lines.none { EDGE_PLANTED in it })
    }
}
