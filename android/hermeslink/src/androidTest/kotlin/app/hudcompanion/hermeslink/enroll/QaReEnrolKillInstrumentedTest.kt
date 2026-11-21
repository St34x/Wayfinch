// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TrustLoad
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * QA T1.376a, SEC-SPEC-14 (identity half) from the spec text: "Given a re-enrolment waiting, When the process is
 * killed and the app reopened, Then the old identity is intact, only the pending alias is deleted". Real
 * AndroidKeyStore, an installed old identity with token and trust, the process dies in the wait.
 */
@RunWith(AndroidJUnit4::class)
class QaReEnrolKillInstrumentedTest {
    private val fx = EdgeFixture()

    @After
    fun cleanUp() = fx.cleanUp()

    @Test
    fun secSpec14_aKilledReEnrolLeavesTheOldKeyTokenAndTrustAndDeletesOnlyThePendingAlias() {
        val old = fx.installed()
        assertTrue(fx.tokens.save(Token(EDGE_OLD_TOKEN)))
        assertTrue(fx.trust.save(TrustLoad.Trusted(EdgeFixture.ORIGIN, listOf(EdgeFixture.PIN))))
        val pending =
            fx.dieAt {
                fx.port.duringSend = { throw EdgeKilled() }
                fx.attempt()
            }
        val both = setOf(old.alias, pending.alias)
        assertEquals("the pending alias exists beside the old key while waiting", both, fx.ours())
        // the app is reopened: a new process over the same storage
        fx.attempt().startupCheck()
        assertEquals("only the pending alias is deleted", setOf(old.alias), fx.ours())
        assertEquals(old.alias, fx.keys.activeAlias())
        assertEquals("the old token", EDGE_OLD_TOKEN, fx.tokenValue())
        val trust = fx.trust.load() as TrustLoad.Trusted
        assertEquals("the old trust", EdgeFixture.ORIGIN, trust.origin)
        assertEquals(listOf(null, null), fx.flags())
        assertNull(EnrolMarker(fx.prefs).read())
        assertEquals(1, fx.port.sends) // no resend of the code
        // a second reopening changes nothing
        fx.attempt().startupCheck()
        assertEquals(setOf(old.alias), fx.ours())
        assertEquals(EDGE_OLD_TOKEN, fx.tokenValue())
    }
}
