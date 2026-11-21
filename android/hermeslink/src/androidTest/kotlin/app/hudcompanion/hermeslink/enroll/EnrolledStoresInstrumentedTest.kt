// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TrustLoad
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * "Enrolled or not" on the real stores (T1.371 rule): [isEnrolled] over the production types (the JVM rows feed it
 * lambdas only, so a swapped or dropped read in the typed overload passed them) and [EnrolEntry.enrolled] over the
 * process' own stores (the screen's only source, `EntryStarter.enrolled`). A partial or revoked store is not enrolled.
 */
@RunWith(AndroidJUnit4::class)
class EnrolledStoresInstrumentedTest {
    private val fx = EdgeFixture()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val notRevoked = { false }

    @After
    fun tearDown() {
        fx.cleanUp()
        EnrolEntry
            .get(context)
            .identity
            .tokens
            .wipe()
    }

    private fun complete() {
        fx.installed()
        assertTrue(fx.tokens.save(Token(EDGE_NEW_TOKEN)))
        assertTrue(fx.trust.save(TrustLoad.Trusted(EdgeFixture.ORIGIN, listOf(EdgeFixture.PIN))))
    }

    @Test
    fun emptyStoresAreNotEnrolled() {
        assertFalse(isEnrolled(fx.keys, fx.tokens, fx.trust, notRevoked))
    }

    @Test
    fun anInstalledIdentityWithTokenAndTrustIsEnrolled() {
        complete()
        assertTrue(isEnrolled(fx.keys, fx.tokens, fx.trust, notRevoked))
    }

    @Test
    fun theSameIdentityWithTheRevokedFlagIsNotEnrolled() {
        complete()
        assertFalse(isEnrolled(fx.keys, fx.tokens, fx.trust) { true })
    }

    @Test
    fun aStoredTokenAloneIsNotEnrolled() {
        assertTrue(fx.tokens.save(Token(EDGE_NEW_TOKEN)))
        assertFalse(isEnrolled(fx.keys, fx.tokens, fx.trust, notRevoked))
    }

    @Test
    fun anInstalledIdentityAloneIsNotEnrolled() {
        fx.installed()
        assertFalse(isEnrolled(fx.keys, fx.tokens, fx.trust, notRevoked))
    }

    @Test
    fun anIdentityAndTokenWithoutTrustIsNotEnrolled() {
        fx.installed()
        assertTrue(fx.tokens.save(Token(EDGE_NEW_TOKEN)))
        assertFalse(isEnrolled(fx.keys, fx.tokens, fx.trust, notRevoked))
    }

    @Test
    fun theProcessEntryAnswersFromItsOwnTokenStore() {
        val entry = EnrolEntry.get(context)
        assertTrue(entry.identity.tokens.save(Token(EDGE_NEW_TOKEN)))
        assertFalse(entry.enrolled()) // a token alone: not enrolled since T1.371
    }
}
