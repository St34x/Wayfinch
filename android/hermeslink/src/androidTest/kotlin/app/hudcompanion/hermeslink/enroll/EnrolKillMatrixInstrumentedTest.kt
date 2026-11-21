// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val INSTALLED_LINE = "identity install result=INSTALLED"
private const val SWAP_ALIAS = "swap_alias"

/** Runs the attempt [arm] builds for a new key until the process dies ([EdgeKilled]); the marker then holds the key. */
internal fun EdgeFixture.dieAt(arm: () -> EnrolAttempt): EnrolmentKey {
    val key = created()
    port.answer = issuedFor(key)
    val attempt = arm()
    assertThrows(EdgeKilled::class.java) { attempt.run(payload, key) }
    assertEquals("the marker left for the next start", key.alias, EnrolMarker(prefs).read())
    return key
}

/** The token value on disk, or null. */
internal fun EdgeFixture.tokenValue(): String? = (tokens.load() as? TokenLoad.Present)?.token?.value

/**
 * T1.376a: the next start after a kill before the swap commit: failed, no resend, the pending key gone, [identity]
 * and the [token] on disk exactly as before the attempt (R3-1: the old identity untouched), nothing staged.
 */
internal fun EdgeFixture.restartKeepsOld(
    identity: Set<String>,
    token: String?,
) {
    assertEquals(EnrolResult.Failed, attempt().startupCheck())
    assertEquals("no resend", 1, port.sends)
    assertEquals("the pending key gone, the identity kept", identity, ours())
    assertEquals("the token kept", token, tokenValue())
    assertEquals("nothing staged", Staged.Absent, staged.load())
    assertNull("no swap record", prefs.getString(SWAP_ALIAS, null))
    assertNull("marker cleared", EnrolMarker(prefs).read())
    assertNull("a later start", attempt().startupCheck())
}

/** T1.376a R3-2: the next start after a kill after the commit finishes the swap: the NEW identity only. */
internal fun EdgeFixture.restartFinishesNew(key: EnrolmentKey) {
    assertEquals(EnrolResult.Stored(EnrolAttempt.UNKNOWN_DEVICE_ID), attempt().startupCheck())
    assertEquals("no resend", 1, port.sends)
    assertEquals("only the new identity", setOf(key.alias), ours())
    assertEquals("the new key active", key.alias, keys.activeAlias())
    assertEquals("the new token", EDGE_NEW_TOKEN, tokenValue())
    assertTrue("the new trust", trust.load() is TrustLoad.Trusted)
    assertEquals("both flags cleared", listOf(null, null), flags())
    assertEquals("nothing staged", Staged.Absent, staged.load())
    assertNull("no swap record", prefs.getString(SWAP_ALIAS, null))
    assertNull("marker cleared", EnrolMarker(prefs).read())
    assertNull("a later start", attempt().startupCheck())
}

/**
 * T1.23e / T1.376a kill at every step of a re-enrolment (an `Error` thrown at the step stands for the process dying
 * there; no catch of the enrolment code stops it), on the real `AndroidKeyStore`: before the swap commit the next
 * start gives the failed state with the old identity and token untouched; from the commit on it finishes the NEW one.
 */
@RunWith(AndroidJUnit4::class)
class EnrolKillMatrixInstrumentedTest {
    private val fx = EdgeFixture()

    @After
    fun cleanUp() = fx.cleanUp()

    @Test
    fun aKillDuringTheWaitKeepsTheOldTokenAndTheFlagsAtTheNextStart() {
        val old = fx.revokedWithOldToken()
        fx.dieAt {
            fx.port.duringSend = { throw EdgeKilled() }
            fx.attempt()
        }
        assertEquals("flags untouched", listOf("1", EDGE_OLD_IDENTITY), fx.flags())
        fx.restartKeepsOld(setOf(old.alias), EDGE_OLD_TOKEN)
        assertEquals("flags untouched", listOf("1", EDGE_OLD_IDENTITY), fx.flags())
    }

    @Test
    fun aKillAtTheCanaryKeepsTheOldTokenAndBothFlags() {
        val old = fx.revokedWithOldToken()
        val killer = EdgePrefs(fx.prefs) { if (EDGE_CANARY in it) throw EdgeKilled() }
        fx.dieAt { fx.attempt(revokePrefs = killer) }
        fx.restartKeepsOld(setOf(old.alias), EDGE_OLD_TOKEN)
        assertEquals("flags untouched", listOf("1", EDGE_OLD_IDENTITY), fx.flags())
    }

    @Test
    fun aKillWhileStagingKeepsTheOldIdentity() {
        val old = fx.revokedWithOldToken()
        fx.dieAt {
            fx.stagedTrustSealer.sealThrows = EdgeKilled()
            fx.attempt()
        }
        assertEquals("the current token untouched", EDGE_OLD_TOKEN, fx.tokenValue())
        fx.restartKeepsOld(setOf(old.alias), EDGE_OLD_TOKEN)
    }

    @Test
    fun aKillAtTheCommitRecordKeepsTheOldIdentity() {
        val old = fx.revokedWithOldToken()
        val killer = EdgePrefs(fx.prefs) { if (SWAP_ALIAS in it) throw EdgeKilled() }
        fx.dieAt { fx.attempt(swapPrefs = killer) }
        fx.restartKeepsOld(setOf(old.alias), EDGE_OLD_TOKEN)
    }

    @Test
    fun aFlagsClearThatFailsAfterTheCommitKeepsTheRecordAndTheNextStartFinishesTheNewIdentity() {
        val old = fx.revokedWithOldToken()
        val refusing = EdgePrefs(fx.prefs) { if (EDGE_PENDING in it) error("planted") }
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        assertEquals(EnrolResult.Failed, fx.attempt(revokePrefs = refusing).run(fx.payload, key))
        assertEquals("the new key kept for the swap", setOf(old.alias, key.alias), fx.ours())
        assertEquals("the new token written", EDGE_NEW_TOKEN, fx.tokenValue())
        assertEquals("the flags kept: never cleared over a token", listOf("1", EDGE_OLD_IDENTITY), fx.flags())
        assertEquals("the swap record kept", key.alias, fx.prefs.getString(SWAP_ALIAS, null))
        assertNull("no marker: the attempt ended", fx.attempt().startupCheck())
        assertEquals("only the new identity", setOf(key.alias), fx.ours())
        assertEquals("the new token", EDGE_NEW_TOKEN, fx.tokenValue())
        assertEquals("both flags cleared", listOf(null, null), fx.flags())
        assertEquals("nothing staged", Staged.Absent, fx.staged.load())
        assertNull("no swap record", fx.prefs.getString(SWAP_ALIAS, null))
    }

    @Test
    fun aKillAtTheCurrentTokenWriteFinishesTheNewIdentity() {
        fx.revokedWithOldToken()
        val key =
            fx.dieAt {
                fx.tokenSealer.sealThrows = EdgeKilled()
                fx.attempt()
            }
        fx.restartFinishesNew(key)
    }

    @Test
    fun aKillAtTheTrustWriteFinishesTheNewIdentity() {
        val old = fx.revokedWithOldToken()
        val key =
            fx.dieAt {
                fx.trustSealer.sealThrows = EdgeKilled()
                fx.attempt()
            }
        assertEquals("the new token is on disk", EDGE_NEW_TOKEN, fx.tokenValue())
        assertEquals("the old key still active until install", old.alias, fx.keys.activeAlias())
        fx.restartFinishesNew(key)
    }
}

/** T1.23e / T1.376a kill at the last steps and on a first enrolment: after `install`, with no old identity. */
@RunWith(AndroidJUnit4::class)
class EnrolLateKillInstrumentedTest {
    private val fx = EdgeFixture()

    @After
    fun cleanUp() = fx.cleanUp()

    @Test
    fun aKillAfterInstallBeforeTheRecordClearGivesStoredAtTheNextStartAndKeepsTheNewToken() {
        fx.revokedWithOldToken()
        fx.killAfterLine = INSTALLED_LINE
        val key = fx.dieAt { fx.attempt() }
        assertEquals("the new identity installed", key.alias, fx.keys.activeAlias())
        fx.restartFinishesNew(key)
    }

    @Test
    fun aKillOfAFirstEnrolmentDuringTheWaitLeavesNoIdentityAndNoToken() {
        fx.dieAt {
            fx.port.duringSend = { throw EdgeKilled() }
            fx.attempt()
        }
        fx.restartKeepsOld(emptySet(), null)
        assertNull("still no identity", fx.keys.activeAlias())
    }

    @Test
    fun aKillOfAFirstEnrolmentAfterTheCommitFinishesTheNewIdentity() {
        val key =
            fx.dieAt {
                fx.trustSealer.sealThrows = EdgeKilled()
                fx.attempt()
            }
        assertNull("no identity yet", fx.keys.activeAlias())
        fx.restartFinishesNew(key)
    }
}
