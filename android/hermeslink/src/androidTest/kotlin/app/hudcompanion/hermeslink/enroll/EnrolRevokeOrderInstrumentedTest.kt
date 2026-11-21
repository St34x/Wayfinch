// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import android.content.Context
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.identity.DeviceKeys
import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.InstallResult
import app.hudcompanion.hermeslink.identity.KeyAttempt
import app.hudcompanion.hermeslink.identity.KeyLevelPolicy
import app.hudcompanion.hermeslink.identity.SealedFile
import app.hudcompanion.hermeslink.identity.Sealer
import app.hudcompanion.hermeslink.identity.ServerTrustStore
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.link.HermesLink
import app.hudcompanion.hermeslink.link.LinkParts
import app.hudcompanion.hermeslink.link.LinkSource
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.hermeslink.link.session.HelloInfo
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.hermeslink.link.tls.DeviceTlsFixture
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerBody
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.generated.HelloGlasses
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.PrivateKey
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val NEW_TOKEN = "throwaway-new-token"
private const val OLD_TOKEN = "throwaway-old-token"
private const val DEVICE_ID = "0123456789abcdef"
private const val CANARY = "link_canary"
private const val PENDING = "wipe_pending"
private const val REVOKED = "revoked_identity"
private val OLD_IDENTITY = "a".repeat(64)

/** Preferences over a real file: the keys of each `commit()` go to [events]; [fails] picks commits to refuse. */
private class OrderPrefs(
    private val inner: SharedPreferences,
    private val events: MutableList<String>,
) : SharedPreferences by inner {
    var fails: (Set<String>) -> Boolean = { false }

    override fun edit(): SharedPreferences.Editor = OrderEditor(inner.edit())

    private inner class OrderEditor(
        private val editor: SharedPreferences.Editor,
    ) : SharedPreferences.Editor by editor {
        private val keys = sortedSetOf<String>()

        override fun putString(
            key: String,
            value: String?,
        ): SharedPreferences.Editor {
            keys += key
            editor.putString(key, value)
            return this
        }

        override fun remove(key: String): SharedPreferences.Editor {
            keys += key
            editor.remove(key)
            return this
        }

        override fun commit(): Boolean {
            if (fails(keys)) return false
            events += "commit " + keys.joinToString(",")
            return editor.commit()
        }
    }
}

/** A pass-through sealer: each token write is the event `seal token`, each key destroy `destroy token`. */
private class OrderSealer(
    private val events: MutableList<String>,
) : Sealer {
    var fails = false
    var destroyFails = false
    var seals = 0

    override fun seal(plain: ByteArray): ByteArray {
        if (fails) throw GeneralSecurityException("planted seal failure")
        seals++
        events += "seal token"
        return plain.copyOf()
    }

    override fun open(sealed: ByteArray): ByteArray = sealed.copyOf()

    override fun destroy() {
        if (destroyFails) throw GeneralSecurityException("planted destroy failure")
        events += "destroy token"
    }
}

/** A sealer for the trust record: no events. */
private object PlainSealer : Sealer {
    override fun seal(plain: ByteArray): ByteArray = plain.copyOf()

    override fun open(sealed: ByteArray): ByteArray = sealed.copyOf()

    override fun destroy() = Unit
}

/**
 * The server side of the link's WebSocket: answers the link's close at once, so `stop()` ends the connection and
 * `MockWebServer.shutdown()` does not give up waiting for it (an unanswered close kept the socket open in one run).
 */
private object ClosingServer : WebSocketListener() {
    override fun onClosing(
        webSocket: WebSocket,
        code: Int,
        reason: String,
    ) {
        webSocket.close(code, null)
    }
}

/**
 * T1.23g: the canary before the token and both revocation flags at enrolment (T1.23e), on the real `AndroidKeyStore`
 * and real preferences. T1.376a: the swap writes the new token over the old one and clears the flags after it, so
 * the flags are never cleared over an old token and nothing current is wiped before the commit.
 */
@RunWith(AndroidJUnit4::class)
class EnrolRevokeOrderInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val run = UUID.randomUUID().toString().replace("-", "")
    private val name = "enrol-order-$run"
    private val dir = File(context.cacheDir, name).apply { mkdirs() }
    private val events = CopyOnWriteArrayList<String>()
    private val lines = CopyOnWriteArrayList<String>()
    private val idLog = IdentityLog { lines += it }
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val order = OrderPrefs(prefs, events)
    private val sealer = OrderSealer(events)
    private val tokens = TokenStore(SealedFile(File(dir, "token.bin"), sealer, idLog, "token"))
    private val trust = ServerTrustStore(SealedFile(File(dir, "trust.bin"), PlainSealer, idLog, "trust"), idLog)
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val keys = DeviceKeys(KeyLevelPolicy { true }, idLog)
    private val ca = HeldCertificate.Builder().certificateAuthority(0).build()
    private val fx = DeviceTlsFixture().apply { serve() }
    private val links = mutableListOf<HermesLink>()

    @After
    fun cleanUp() {
        sealer.destroyFails = false
        links.forEach { link -> thread(isDaemon = true, name = "t123g-stop") { link.stop() }.join(STOP_MS) }
        fx.server.shutdown()
        val ours = keyStore.aliases().toList().filter { it.startsWith("hermeslink-id-") }
        ours.forEach(keyStore::deleteEntry)
        tokens.wipe()
        File(dir, "trust.bin").delete()
        dir.delete()
        context.deleteSharedPreferences(name)
    }

    private fun installs() = lines.count { it.startsWith("identity install result=") }

    private fun created(): EnrolmentKey = (keys.newEnrolmentKey() as KeyAttempt.Created).key

    private fun certFor(key: EnrolmentKey): HeldCertificate =
        HeldCertificate
            .Builder()
            .keyPair(keyStore.getCertificate(key.alias).publicKey, keyStore.getKey(key.alias, null) as PrivateKey)
            .signedBy(ca)
            .build()

    private fun handle(key: EnrolmentKey): EnrolResult {
        val pem = certFor(key).certificatePem().replace("\n", "\\n")
        val body = """{"cert":"$pem","token":"$NEW_TOKEN","deviceId":"$DEVICE_ID"}"""
        val log = EnrolAnswerLog { lines += it }
        val outcome = EnrolOutcome.Answered(EnrolAnswer.of(200, EnrolAnswerBody { body.toByteArray() }, log))
        val payload = EnrolmentPayload.Parsed(fx.origin(), DeviceTlsFixture.HOST, "code", listOf(fx.rootPin()))
        val stores =
            EnrolStores(
                keys,
                tokens,
                trust,
                RevokeWiring(order, tokens, RevocationLog { }),
                MemoryStaged(),
                MemorySwapRecord(),
            )
        return EnrolResultHandler(stores, log).handle(payload, key, outcome)
    }

    private fun flags(): List<String?> = listOf(prefs.getString(PENDING, null), prefs.getString(REVOKED, null))

    /** The state a revocation whose token wipe did not finish leaves: both flags set and the old token stored. */
    private fun revokedWithOldToken() {
        val editor = prefs.edit().putString(PENDING, "1")
        editor.putString(REVOKED, OLD_IDENTITY).commit()
        tokens.save(Token(OLD_TOKEN))
        sealer.seals = 0
        events.clear()
    }

    /** A new link over the same preferences and token store, as the owner of the link builds it after `Stored`. */
    private fun newLink(): HermesLink {
        val inputs = { LinkInputs(trust.load(), tokens.load(), fx.identity()) }
        val hello = HelloInfo("0.1.0", "sha256:" + "a".repeat(HASH_HEX), HelloGlasses("G2", "1.2.3"))
        val revoke = RevokeWiring(prefs, tokens, RevocationLog { })
        val parts = LinkParts(LinkSource(inputs, fx.planner()), revoke, hello, SessionLog { })
        return HermesLink(parts).also { links += it }
    }

    @Test
    fun row1TheCanaryThenTheNewTokenThenBothFlagsClearAndTheNextLinkStartUsesTheNewToken() {
        revokedWithOldToken()
        val key = created()
        assertEquals(EnrolResult.Stored(DEVICE_ID), handle(key))
        val expected = listOf("commit $CANARY", "seal token", "commit $PENDING", "commit $REVOKED")
        assertEquals("order recorded by the fakes (T1.376a: no wipe, the token is overwritten)", expected, events)
        fx.server.enqueue(MockResponse().withWebSocketUpgrade(ClosingServer))
        newLink().start()
        val request = checkNotNull(fx.server.takeRequest(QUIET_S, TimeUnit.SECONDS)) { "the new link made no request" }
        assertEquals(listOf("Bearer $NEW_TOKEN"), request.headers.values("Authorization"))
    }

    @Test
    fun row2ACanaryWriteThatFailsGivesFailedNoTokenAndNoInstall() {
        order.fails = { CANARY in it }
        val key = created()
        assertEquals(EnrolResult.Failed, handle(key))
        assertEquals("token writes", 0, sealer.seals)
        assertEquals(TokenLoad.Missing, tokens.load())
        assertEquals("install calls", 0, installs())
        assertFalse("pending alias", keyStore.containsAlias(key.alias))
    }

    /** T1.376a: after the commit a refused flags clear keeps the revoked flag over the new token; no install. */
    @Test
    fun row3AClearThatReturnsFalseAfterTheCommitKeepsTheRevokedFlagAndNoInstall() {
        prefs.edit().putString(REVOKED, OLD_IDENTITY).commit()
        order.fails = { REVOKED in it }
        val key = created()
        assertEquals(EnrolResult.Failed, handle(key))
        assertEquals("the revoked flag kept", OLD_IDENTITY, prefs.getString(REVOKED, null))
        assertTrue("the new token written", tokens.load() is TokenLoad.Present)
        assertEquals("install calls", 0, installs())
        assertTrue("the pending key kept for the swap", keyStore.containsAlias(key.alias))
    }

    /** T1.376a: a token save that fails after the commit leaves the old token and both flags; the old key active. */
    @Test
    fun row4AReEnrolmentWhoseTokenSaveThrowsKeepsTheOldTokenAndBothFlags() {
        val old = created()
        assertEquals(InstallResult.INSTALLED, keys.install(old.alias, certFor(old).certificate.encoded))
        revokedWithOldToken()
        sealer.fails = true
        val key = created()
        assertEquals(EnrolResult.Failed, handle(key))
        assertEquals("no flag commit, no wipe", listOf("commit $CANARY"), events)
        assertEquals("the old token kept", OLD_TOKEN, (tokens.load() as TokenLoad.Present).token.value)
        assertEquals("both flags kept", listOf("1", OLD_IDENTITY), flags())
        assertEquals(old.alias, keys.activeAlias())
    }

    /** T1.376a: the same refused clear on a revoked phone: the old token replaced by the new, the revoked flag kept. */
    @Test
    fun row5AFlagsClearThatFailsAfterTheTokenWriteNeverClearsOverTheOldToken() {
        revokedWithOldToken()
        order.fails = { REVOKED in it }
        val key = created()
        assertEquals(EnrolResult.Failed, handle(key))
        assertEquals("the new token", NEW_TOKEN, (tokens.load() as TokenLoad.Present).token.value)
        assertEquals("the revoked flag kept", OLD_IDENTITY, prefs.getString(REVOKED, null))
        assertTrue("the pending key kept for the swap", keyStore.containsAlias(key.alias))
    }

    /** T1.376a: the old token is overwritten, never destroyed first, so a key destroy that fails changes nothing. */
    @Test
    fun row6TheOldTokenIsOverwrittenNeverDestroyed() {
        revokedWithOldToken()
        sealer.destroyFails = true
        val key = created()
        assertEquals(EnrolResult.Stored(DEVICE_ID), handle(key))
        assertFalse("no token destroy", events.contains(WIPE))
        assertEquals("both flags cleared", listOf(null, null), flags())
        assertEquals("the new token", NEW_TOKEN, (tokens.load() as TokenLoad.Present).token.value)
        assertEquals(key.alias, keys.activeAlias())
    }

    private companion object {
        const val WIPE = "destroy token"
        const val HASH_HEX = 64
        const val QUIET_S = 5L
        const val STOP_MS = 5_000L
    }
}
