// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException

private fun hexSha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * T1.23e edge paths of the whole attempt on the real `AndroidKeyStore` and real preferences: the success path end to
 * end, a marker call that throws, a cancellation and an interrupt inside the result handling, a revoked identity that
 * enrols again, and the answers that spend nothing or may have spent the code.
 */
@RunWith(AndroidJUnit4::class)
class EnrolEdgePathsInstrumentedTest {
    private val fx = EdgeFixture()

    @After
    fun cleanUp() = fx.cleanUp()

    private fun assertNoSecretLogged() {
        val secrets = listOf(EDGE_PLANTED, EDGE_NEW_TOKEN, EDGE_OLD_TOKEN, EdgeFixture.CODE)
        assertTrue("no secret or message in ${fx.lines}", fx.lines.none { line -> secrets.any { it in line } })
    }

    @Test
    fun aRunWithAnIssuedAnswerStoresIdentityTokenAndPinsAndLeavesNoMarker() {
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), fx.attempt().run(fx.payload, key))
        assertEquals("requests", 1, fx.port.sends)
        assertEquals("the identity", key.alias, fx.keys.activeAlias())
        assertEquals("the token", EDGE_NEW_TOKEN, (fx.tokens.load() as TokenLoad.Present).token.value)
        val trusted = fx.trust.load() as TrustLoad.Trusted
        assertEquals("the origin as parsed", EdgeFixture.ORIGIN, trusted.origin)
        assertEquals("the pins as parsed", listOf(EdgeFixture.PIN), trusted.pins)
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
        assertNull("the next start", fx.attempt().startupCheck())
        assertNoSecretLogged()
    }

    @Test
    fun aMarkerWriteThatThrowsSendsNothingGivesNotUsableAndTheAliasGone() {
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        val broken = EdgePrefs(fx.prefs) { error(EDGE_PLANTED) }
        assertEquals(EnrolResult.NotUsable, fx.attempt(markerPrefs = broken).run(fx.payload, key))
        assertEquals("requests", 0, fx.port.sends)
        assertEquals("the attempt's alias gone", emptySet<String>(), fx.ours())
        assertTrue(fx.lines.contains("enrol marker_write failed error=IllegalStateException"))
        assertNull("no marker", EnrolMarker(fx.prefs).read())
        assertNoSecretLogged()
    }

    @Test
    fun aMarkerClearThatThrowsAfterStoredKeepsTheResultAndTheNextStartGivesStoredWithTheTokenKept() {
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        var commits = 0
        val flaky = EdgePrefs(fx.prefs) { if (++commits == 2) error(EDGE_PLANTED) }
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), fx.attempt(markerPrefs = flaky).run(fx.payload, key))
        assertEquals("the marker stays", key.alias, EnrolMarker(fx.prefs).read())
        assertTrue(fx.lines.contains("enrol marker_clear failed error=IllegalStateException"))
        assertTrue(fx.lines.contains("enrol_marker clear failed"))
        assertEquals(EnrolResult.Stored(EnrolAttempt.UNKNOWN_DEVICE_ID), fx.attempt().startupCheck())
        assertNull("marker cleared at the next start", EnrolMarker(fx.prefs).read())
        assertEquals("the token kept", EDGE_NEW_TOKEN, (fx.tokens.load() as TokenLoad.Present).token.value)
        assertEquals("the identity kept", key.alias, fx.keys.activeAlias())
        assertEquals("requests", 1, fx.port.sends)
        assertNoSecretLogged()
    }

    /** T1.376a: a cancellation while staging is rethrown; the next start keeps the old identity whole. */
    @Test
    fun aCancellationWhileStagingIsRethrownAndTheNextStartKeepsTheOldIdentity() {
        val old = fx.revokedWithOldToken()
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        fx.stagedTokenSealer.sealThrows = CancellationException(EDGE_PLANTED)
        assertThrows(CancellationException::class.java) { fx.attempt().run(fx.payload, key) }
        assertEquals("the marker left", key.alias, EnrolMarker(fx.prefs).read())
        assertTrue("the pending alias kept", key.alias in fx.ours())
        assertEquals("no line for a cancellation", emptyList<String>(), fx.lines.filter { "Cancellation" in it })
        assertEquals(EnrolResult.Failed, fx.attempt().startupCheck())
        assertEquals("only the old identity", setOf(old.alias), fx.ours())
        assertEquals("the old token kept", EDGE_OLD_TOKEN, fx.tokenValue())
        assertEquals("flags untouched", listOf("1", EDGE_OLD_IDENTITY), fx.flags())
        assertEquals("requests", 1, fx.port.sends)
        assertNoSecretLogged()
    }

    /**
     * T1.376a: the flag refuses the new key (its SPKI is the revoked one) after the commit, so the swap stays
     * unfinished and the phone stays revoked; a later enrolment with a new key replaces the record and finishes.
     */
    @Test
    fun aRevokedIdentityEnrolledAgainStaysRevokedAndANewKeyThenStoresAndClearsTheFlags() {
        val old = fx.revokedWithOldToken()
        val key = fx.created()
        val same = hexSha256(key.spkiDer())
        val editor = fx.prefs.edit().putString(EDGE_REVOKED, same)
        assertTrue(editor.commit())
        fx.port.answer = fx.issuedFor(key)
        assertEquals(EnrolResult.Failed, fx.attempt().run(fx.payload, key))
        assertTrue(fx.lines.contains("enrol_store failed step=swap"))
        assertTrue(fx.lines.contains("identity swap step=flags failed"))
        assertEquals("the revoked flag kept", same, fx.prefs.getString(EDGE_REVOKED, null))
        assertEquals("the old key active, the new one kept for the swap", setOf(old.alias, key.alias), fx.ours())
        val next = fx.created()
        fx.port.answer = fx.issuedFor(next)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), fx.attempt().run(fx.payload, next))
        assertEquals("both flags cleared", listOf(null, null), fx.flags())
        assertEquals("the new token", EDGE_NEW_TOKEN, fx.tokenValue())
        assertEquals("the new identity only", setOf(next.alias), fx.ours())
    }

    /** T1.376a: a flag clear that reports failure after its memory write never leaves the old token under it. */
    @Test
    fun aRevokedFlagClearThatFailsAfterTheMemoryWriteNeverLeavesTheOldToken() {
        fx.revokedWithOldToken()
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        val memoryFirst = EdgePrefs(fx.prefs, reportsFailure = { EDGE_REVOKED in it })
        fx.attempt(revokePrefs = memoryFirst).run(fx.payload, key)
        assertEquals("the old token replaced before the flags clear", EDGE_NEW_TOKEN, fx.tokenValue())
        assertTrue("the new key kept", key.alias in fx.ours())
        fx.attempt().startupCheck()
        assertEquals("the new identity only after the next start", setOf(key.alias), fx.ours())
        assertEquals(key.alias, fx.keys.activeAlias())
    }

    @Test
    fun aCodeOfTheWrongShapeIsNotSentGivesNotUsableAndLeavesNoMarkerOrAlias() {
        val key = fx.created()
        val bad = EnrolmentPayload.Parsed(EdgeFixture.ORIGIN, EdgeFixture.HOST, "short-code", listOf(EdgeFixture.PIN))
        assertEquals(EnrolResult.NotUsable, fx.attempt().run(bad, key))
        assertEquals("requests", 0, fx.port.sends)
        assertEquals("the attempt's alias gone", emptySet<String>(), fx.ours())
        assertNull("no marker", EnrolMarker(fx.prefs).read())
        assertTrue(fx.lines.contains("enrol_prepare outcome=BAD_CODE"))
        assertTrue("the code is never logged", fx.lines.none { "short-code" in it })
    }

    @Test
    fun aNoAnswerOrAnUnsentRequestKeepsTheOldIdentityTokenAndFlagsAndClearsTheMarker() {
        val old = fx.revokedWithOldToken()
        val noAnswer = fx.created()
        fx.port.answer = EnrolOutcome.NoAnswer("SocketTimeoutException", timedOut = true)
        assertEquals(EnrolResult.AskNewLink, fx.attempt().run(fx.payload, noAnswer))
        val unsent = fx.created()
        fx.port.answer = EnrolOutcome.NotSent("BAD_PINS")
        assertEquals(EnrolResult.NotUsable, fx.attempt().run(fx.payload, unsent))
        assertEquals("only the old identity", setOf(old.alias), fx.ours())
        assertEquals("the old token kept", EDGE_OLD_TOKEN, (fx.tokens.load() as TokenLoad.Present).token.value)
        assertEquals("flags untouched", listOf("1", EDGE_OLD_IDENTITY), fx.flags())
        assertNull("marker cleared", EnrolMarker(fx.prefs).read())
        assertNull("the next start", fx.attempt().startupCheck())
    }
}

/** An `InterruptedException` inside the result handling is a failure, and the handler restores the interrupt flag. */
@RunWith(AndroidJUnit4::class)
class EnrolInterruptInstrumentedTest {
    private val fx = EdgeFixture()

    @After
    fun cleanUp() = fx.cleanUp()

    @Test
    fun anInterruptWhileStagingInTheHandlerGivesFailedRestoresTheFlagAndKeepsTheOldToken() {
        fx.revokedWithOldToken()
        val key = fx.created()
        val revoke = RevokeWiring(fx.prefs, fx.tokens, RevocationLog { })
        val stores = EnrolStores(fx.keys, fx.tokens, fx.trust, revoke, fx.staged, PrefsSwapRecord(fx.prefs))
        fx.stagedTokenSealer.sealThrows = InterruptedException(EDGE_PLANTED)
        val result = EnrolResultHandler(stores, fx.log).handle(fx.payload, key, fx.issuedFor(key))
        val interrupted = Thread.interrupted()
        assertEquals(EnrolResult.Failed, result)
        assertTrue("the interrupt flag restored", interrupted)
        assertTrue(fx.lines.contains("enrol swap_stage failed error=InterruptedException"))
        assertEquals("the old token kept", EDGE_OLD_TOKEN, fx.tokenValue())
        assertFalse("the pending alias abandoned", key.alias in fx.ours())
        assertTrue("the planted message is never logged", fx.lines.none { EDGE_PLANTED in it })
    }

    @Test
    fun anInterruptWhileStagingInARunGivesFailedKeepsTheOldTokenAndTheAliasGone() {
        fx.revokedWithOldToken()
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        fx.stagedTokenSealer.sealThrows = InterruptedException(EDGE_PLANTED)
        val result = fx.attempt().run(fx.payload, key)
        Thread.interrupted() // clear the flag for the next test; the handler row asserts it
        assertEquals(EnrolResult.Failed, result)
        assertTrue(fx.lines.contains("enrol swap_stage failed error=InterruptedException"))
        assertEquals("the old token kept", EDGE_OLD_TOKEN, fx.tokenValue())
        assertFalse("the pending alias abandoned", key.alias in fx.ours())
        assertTrue("the planted message is never logged", fx.lines.none { EDGE_PLANTED in it })
    }
}
