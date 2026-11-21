// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.identity.Token
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val SWAP_ALIAS = "swap_alias"

/**
 * SEC-SPEC-02 (T1.376a, S3 B1 point 3) on the real `AndroidKeyStore`: a re-enrolment's swap calls the link stop hook
 * after the commit record is on disk, BEFORE the new token is written (QA I-1) and while the OLD key still exists
 * and is the active one (so the stop happens before `install` retires it), and the restart hook only after the
 * install (new key active,
 * old key gone). A stop hook that throws keeps the old key; the next start finishes the new identity. Planted
 * negative (run by hand): the stop step moved after `install` makes the first row red (`old=false`).
 */
@RunWith(AndroidJUnit4::class)
class SwapStopsOldLinkInstrumentedTest {
    private val fx = EdgeFixture()

    @After
    fun cleanUp() = fx.cleanUp()

    @Test
    fun theOldLinkStopsAfterTheCommitWhileTheOldKeyIsActiveAndRestartsAfterTheInstall() {
        val old = fx.installed()
        assertTrue(fx.tokens.save(Token(EDGE_OLD_TOKEN)))
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        val seen = mutableListOf<String>()
        val links = fx.links
        links.onStop {
            val record = fx.prefs.getString(SWAP_ALIAS, null) == key.alias
            val active = fx.keys.activeAlias() == old.alias
            val oldToken = fx.tokenValue() == EDGE_OLD_TOKEN
            seen += "stop record=$record oldToken=$oldToken old=${old.alias in fx.ours()} $active"
        }
        links.onStarted { seen += "start new=${fx.keys.activeAlias() == key.alias} old=${old.alias in fx.ours()}" }
        assertTrue(fx.attempt().run(fx.payload, key) is EnrolResult.Stored)
        assertEquals(listOf("stop record=true oldToken=true old=true true", "start new=true old=false"), seen)
    }

    @Test
    fun aStopHookThatThrowsKeepsTheOldKeyAndTheNextStartFinishesTheNewIdentity() {
        val old = fx.installed()
        assertTrue(fx.tokens.save(Token(EDGE_OLD_TOKEN)))
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        val links = fx.links
        links.onStop { error("planted") }
        assertEquals(EnrolResult.Failed, fx.attempt().run(fx.payload, key))
        assertTrue("the old key kept while its link may run", old.alias in fx.ours())
        assertEquals("the swap record kept", key.alias, fx.prefs.getString(SWAP_ALIAS, null))
        fx.links = SwapLinks()
        fx.attempt().startupCheck()
        assertEquals("only the new identity after the next start", setOf(key.alias), fx.ours())
        assertEquals(EDGE_NEW_TOKEN, fx.tokenValue())
    }
}
