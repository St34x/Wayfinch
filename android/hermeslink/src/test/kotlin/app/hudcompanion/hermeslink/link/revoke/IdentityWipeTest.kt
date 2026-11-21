// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.revoke

import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.hermeslink.enroll.isEnrolled
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.SealedFile
import app.hudcompanion.hermeslink.identity.ServerTrustStore
import app.hudcompanion.hermeslink.identity.SoftwareSealer
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.identity.TrustLoad
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * T1.371: the revoked signal wipes the whole identity (token, trust record, aliases), the phone then reads as not
 * enrolled, and a wipe that fails is reported while the other wipes still run. The aliases are a counting stand-in
 * here (the Keystore part runs on api36). Planted negative: the sequence without [registerIdentityWipe] keeps the
 * trust record (the old behaviour), and the revoked flag alone already makes the phone "not enrolled".
 */
class IdentityWipeTest {
    @TempDir
    lateinit var dir: File

    private val fake = FakePrefs()
    private val idLog = IdentityLog { }
    private val tokens by lazy { TokenStore(SealedFile(File(dir, "token.bin"), SoftwareSealer(), idLog, "token")) }
    private val trust by lazy {
        ServerTrustStore(SealedFile(File(dir, "trust.bin"), SoftwareSealer(), idLog, "trust"), idLog)
    }
    private val record = TrustLoad.Trusted("https://good.example", listOf("sha256/" + "A".repeat(43) + "="))
    private var alias: String? = "hermeslink-id-old"
    private val order = mutableListOf<String>()

    private fun wiring(withIdentityWipe: Boolean): RevokeWiring {
        assertTrue(tokens.save(Token("old-token")))
        assertTrue(trust.save(record))
        val wiring = RevokeWiring(fake.prefs, tokens, RevocationLog { })
        if (withIdentityWipe) {
            val trustWipe = { trust.wipe().also { order += "trust" } }
            registerIdentityWipe(wiring.sequence, trustWipe) { true.also { alias = null }.also { order += "keys" } }
        }
        return wiring
    }

    private fun enrolled(wiring: RevokeWiring) = isEnrolled({ alias }, tokens::load, trust::load, wiring.flag::isSet)

    @Test
    fun `the revoked signal wipes token, trust record and aliases and the phone is not enrolled`() {
        val wiring = wiring(withIdentityWipe = true)
        val result = wiring.sequence.onSignal(true)
        assertEquals(emptyList<Any>(), result?.failures)
        assertEquals(TokenLoad.Missing, tokens.load())
        assertEquals(TrustLoad.Missing, trust.load())
        assertEquals(null, alias)
        assertEquals(listOf("trust", "keys"), order)
        assertFalse(enrolled(wiring))
    }

    @Test
    fun `a failed trust wipe is reported in step 3 and the aliases are still wiped`() {
        val wiring = RevokeWiring(fake.prefs, tokens, RevocationLog { })
        registerIdentityWipe(wiring.sequence, { false }) { true.also { alias = null } }
        val result = checkNotNull(wiring.sequence.onSignal(true))
        assertEquals(listOf(RevocationStep.WIPE_SECRETS), result.failures.map { it.step })
        assertEquals(null, alias)
        assertFalse(enrolled(wiring), "the revoked flag keeps it not enrolled")
    }

    @Test
    fun `planted negative - without the identity wipe the trust record and alias stay`() {
        val wiring = wiring(withIdentityWipe = false)
        wiring.sequence.onSignal(true)
        assertTrue(trust.load() is TrustLoad.Trusted, "the old T1.24 behaviour kept the trust record")
        assertEquals("hermeslink-id-old", alias)
        assertFalse(enrolled(wiring), "still not enrolled: the revoked flag is part of the rule")
    }

    @Test
    fun `an unmarked refusal wipes nothing`() {
        val wiring = wiring(withIdentityWipe = true)
        assertEquals(null, wiring.sequence.onSignal(false))
        assertTrue(trust.load() is TrustLoad.Trusted)
        assertTrue(tokens.load() is TokenLoad.Present)
        assertTrue(enrolled(wiring))
    }
}
