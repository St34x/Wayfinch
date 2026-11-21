// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.identity.EcKeyGenerator
import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.hermeslink.link.revoke.registerIdentityWipe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * T1.371 [operator 2026-11-04] on the real `AndroidKeyStore` and real preferences: the revoked signal erases the
 * token, the trust record and the identity aliases, the phone reads as not enrolled, and a fresh enrolment over the
 * same storage (the fake enrolment server answer of [EdgeFixture]) stores a new identity that is enrolled again.
 * Planted negative: the same revocation without [registerIdentityWipe] keeps the old alias and trust record.
 */
@RunWith(AndroidJUnit4::class)
class RevokeReenrolInstrumentedTest {
    private val fx = EdgeFixture()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @After
    fun tearDown() = fx.cleanUp()

    private fun wiring(withIdentityWipe: Boolean = true): RevokeWiring =
        RevokeWiring(fx.prefs, fx.tokens, RevocationLog { }).also {
            if (withIdentityWipe) registerIdentityWipe(it.sequence, fx.trust::wipe, fx.keys::wipeIdentity)
        }

    private fun enrolOnce(): EnrolmentKey {
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), fx.attempt().run(fx.payload, key))
        return key
    }

    @Test
    fun theRevokedSignalWipesTheIdentityAndAFreshEnrolmentWorks() {
        enrolOnce()
        val wiring = wiring()
        assertTrue(isEnrolled(fx.keys, fx.tokens, fx.trust, wiring.flag::isSet))
        assertEquals(emptyList<Any>(), wiring.sequence.onSignal(true)?.failures)
        assertEquals("no alias of the old identity", emptySet<String>(), fx.ours())
        assertEquals(TokenLoad.Missing, fx.tokens.load())
        assertEquals(TrustLoad.Missing, fx.trust.load())
        assertFalse(isEnrolled(fx.keys, fx.tokens, fx.trust, wiring.flag::isSet))

        val next = enrolOnce()
        assertEquals(setOf(next.alias), fx.ours())
        assertEquals(next.alias, fx.keys.activeAlias())
        assertTrue("enrolled again, revoked flag cleared", isEnrolled(fx.keys, fx.tokens, fx.trust, wiring.flag::isSet))
    }

    @Test
    fun aPendingAttemptKeyIsNotWiped() {
        enrolOnce()
        val pending = fx.created()
        wiring().sequence.onSignal(true)
        assertEquals(setOf(pending.alias), fx.ours())
        assertEquals(null, fx.keys.activeAlias())
    }

    @Test
    fun plantedNegativeWithoutTheIdentityWipeTheOldIdentityStays() {
        val old = enrolOnce()
        val wiring = wiring(withIdentityWipe = false)
        wiring.sequence.onSignal(true)
        assertEquals(old.alias, fx.keys.activeAlias())
        assertTrue(fx.trust.load() is TrustLoad.Trusted)
        assertTrue("the revoked flag is set (and alone reads as not enrolled)", wiring.flag.isSet())
    }

    @Test
    fun theProcessEntryWipesItsTrustRecordOnTheRevokedSignal() {
        val entry = EnrolEntry.get(context)
        val trust = entry.identity.serverTrust
        assertTrue(trust.save(TrustLoad.Trusted(EdgeFixture.ORIGIN, listOf(EdgeFixture.PIN))))
        try {
            entry.revoke.sequence.onSignal(true)
            assertEquals(TrustLoad.Missing, trust.load())
            assertFalse(entry.enrolled())
        } finally {
            trust.wipe()
            assertTrue(entry.revoke.clearAfterNewEnrolment("b".repeat(SPKI_HEX)))
        }
    }

    @Test
    fun aFlagLeftByAKilledProcessMakesTheNextProcessEntryFinishTheWipe() {
        val killed = EnrolEntry.get(context)
        val trust = killed.identity.serverTrust
        assertTrue(trust.save(TrustLoad.Trusted(EdgeFixture.ORIGIN, listOf(EdgeFixture.PIN))))
        killed.revoke.flag.set("c".repeat(SPKI_HEX)) // step 0 stored, then the process died before step 3
        try {
            val next = EnrolEntry(context, EcKeyGenerator { error("no key made") }, platformTrust(), NoLinkLog)
            assertFalse(next.enrolled())
            assertEquals("the next start finished the wipe", TrustLoad.Missing, next.identity.serverTrust.load())
        } finally {
            trust.wipe()
            assertTrue(killed.revoke.clearAfterNewEnrolment("b".repeat(SPKI_HEX)))
        }
    }

    private fun platformTrust(): X509TrustManager =
        TrustManagerFactory
            .getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(null as KeyStore?) }
            .trustManagers
            .filterIsInstance<X509TrustManager>()
            .first()

    private companion object {
        const val SPKI_HEX = 64
    }
}
