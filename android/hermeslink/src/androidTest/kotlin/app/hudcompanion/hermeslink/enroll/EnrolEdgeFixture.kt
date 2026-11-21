// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import android.content.Context
import android.content.SharedPreferences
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
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerBody
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolRequest
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.tls.HeldCertificate
import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

internal const val EDGE_NEW_TOKEN = "throwaway-new-token"
internal const val EDGE_OLD_TOKEN = "throwaway-old-token"
internal const val EDGE_DEVICE_ID = "0123456789abcdef"
internal const val EDGE_CANARY = "link_canary"
internal const val EDGE_PENDING = "wipe_pending"
internal const val EDGE_REVOKED = "revoked_identity"
internal const val EDGE_PLANTED = "planted-secret-message-7d2e"
internal val EDGE_OLD_IDENTITY = "a".repeat(64)

/** A process kill: an [Error], so no catch of the enrolment code (every one takes an `Exception`) can stop it. */
internal class EdgeKilled : Error("process killed")

/**
 * Preferences over a real file; each `commit()` first goes to [beforeCommit] with its keys (it may throw). A commit
 * for which [reportsFailure] holds is applied and then reports `false`, as Android's memory-first `commit()` does.
 */
internal class EdgePrefs(
    private val inner: SharedPreferences,
    private val reportsFailure: (Set<String>) -> Boolean = { false },
    private val beforeCommit: (Set<String>) -> Unit = {},
) : SharedPreferences by inner {
    override fun edit(): SharedPreferences.Editor = EdgeEditor(inner.edit())

    private inner class EdgeEditor(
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
            beforeCommit(keys)
            return editor.commit() && !reportsFailure(keys)
        }
    }
}

/**
 * A pass-through sealer; [sealThrows] and [destroyThrows] are thrown once, by the next seal or key destroy;
 * [beforeSeal] runs at every seal, before [sealThrows] (a test arms another store's failure at this store's write).
 */
internal class EdgeSealer : Sealer {
    var sealThrows: Throwable? = null
    var destroyThrows: Throwable? = null
    var beforeSeal: () -> Unit = {}

    override fun seal(plain: ByteArray): ByteArray {
        beforeSeal()
        sealThrows?.let {
            sealThrows = null
            throw it
        }
        return plain.copyOf()
    }

    override fun open(sealed: ByteArray): ByteArray = sealed.copyOf()

    override fun destroy() {
        destroyThrows?.let {
            destroyThrows = null
            throw it
        }
    }
}

/** The client seam: the real `prepare`; `send` counts, runs [duringSend], then gives [answer]. */
internal class EdgePort(
    private val real: EnrolClient,
) : EnrolPort {
    var answer: EnrolOutcome? = null
    var duringSend: () -> Unit = {}
    var sends = 0

    override fun prepare(
        payload: EnrolmentPayload.Parsed,
        key: EnrolmentKey,
    ): EnrolRequest.Ready? = real.prepare(payload, key)

    override fun send(
        payload: EnrolmentPayload.Parsed,
        request: EnrolRequest.Ready,
    ): EnrolOutcome {
        sends++
        duringSend()
        return checkNotNull(answer) { "no answer queued" }
    }
}

/**
 * The storage of one enrolment test on the real `AndroidKeyStore` and real preferences; a runner built by [attempt]
 * stands for each process start over the same storage. Call [cleanUp] after the test.
 */
internal class EdgeFixture {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "enrol-edge-" + UUID.randomUUID().toString().replace("-", "")
    private val dir = File(context.cacheDir, name).apply { mkdirs() }
    private val ca = HeldCertificate.Builder().certificateAuthority(0).build()
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val lines = CopyOnWriteArrayList<String>()

    /** An identity-log line that, once, throws [EdgeKilled] right after it is logged (the install is then done). */
    var killAfterLine: String? = null
    private val idLog =
        IdentityLog {
            lines += it
            if (it == killAfterLine) {
                killAfterLine = null
                throw EdgeKilled()
            }
        }
    val log = EnrolAnswerLog { lines += it }
    val prefs: SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    val tokenSealer = EdgeSealer()
    val trustSealer = EdgeSealer()
    val tokens = TokenStore(SealedFile(File(dir, "token.bin"), tokenSealer, idLog, "token"))
    val trust = ServerTrustStore(SealedFile(File(dir, "trust.bin"), trustSealer, idLog, "trust"), idLog)

    /** T1.376a: the staged records of the swap, on disk beside the current ones under their own sealers. */
    val stagedTokenSealer = EdgeSealer()
    val stagedTrustSealer = EdgeSealer()
    val staged =
        StagedStores(
            TokenStore(SealedFile(File(dir, "token-staged.bin"), stagedTokenSealer, idLog, "token")),
            ServerTrustStore(SealedFile(File(dir, "trust-staged.bin"), stagedTrustSealer, idLog, "trust"), idLog),
        )
    val keys = DeviceKeys(KeyLevelPolicy { true }, idLog)
    val port = EdgePort(EnrolClient(log))
    val payload = EnrolmentPayload.Parsed(ORIGIN, HOST, CODE, listOf(PIN))

    /** SEC-SPEC-02: the link side of the swaps of the runners [attempt] builds from now on. */
    var links = SwapLinks()

    fun cleanUp() {
        ours().forEach(keyStore::deleteEntry)
        tokens.wipe()
        staged.wipe()
        File(dir, "trust.bin").delete()
        dir.delete()
        context.deleteSharedPreferences(name)
    }

    /** Every alias of ours in the Keystore, pending or installed. */
    fun ours(): Set<String> =
        keyStore
            .aliases()
            .toList()
            .filter { it.startsWith("hermeslink-id-") }
            .toSet()

    fun created(): EnrolmentKey = (keys.newEnrolmentKey() as KeyAttempt.Created).key

    private fun certFor(key: EnrolmentKey): HeldCertificate =
        HeldCertificate
            .Builder()
            .keyPair(keyStore.getCertificate(key.alias).publicKey, keyStore.getKey(key.alias, null) as PrivateKey)
            .signedBy(ca)
            .build()

    /** An installed identity, as a phone enrolled earlier has. */
    fun installed(): EnrolmentKey {
        val key = created()
        check(keys.install(key.alias, certFor(key).certificate.encoded) == InstallResult.INSTALLED) { "install" }
        lines.clear()
        return key
    }

    /** The state a revocation whose token wipe did not finish leaves: an identity, both flags set, an old token. */
    fun revokedWithOldToken(): EnrolmentKey {
        val old = installed()
        check(tokens.save(Token(EDGE_OLD_TOKEN))) { "old token" }
        val editor = prefs.edit().putString(EDGE_PENDING, "1")
        check(editor.putString(EDGE_REVOKED, EDGE_OLD_IDENTITY).commit()) { "flags" }
        return old
    }

    fun flags(): List<String?> = listOf(prefs.getString(EDGE_PENDING, null), prefs.getString(EDGE_REVOKED, null))

    /** A `200` whose certificate is for [key]'s public key. */
    fun issuedFor(key: EnrolmentKey): EnrolOutcome {
        val pem = certFor(key).certificatePem().replace("\n", "\\n")
        val body = """{"cert":"$pem","token":"$EDGE_NEW_TOKEN","deviceId":"$EDGE_DEVICE_ID"}"""
        return EnrolOutcome.Answered(EnrolAnswer.of(OK, EnrolAnswerBody { body.toByteArray() }, log))
    }

    /**
     * A runner as the process builds it at each start: new objects over the same storage ([gate]: one per start).
     * A test that builds an [EnrolAttempt] or [EnrolMarker] itself always passes a gate: the default
     * [EnrolStartupGate.PROCESS] is shared by every test in the instrumentation process (REV T1.23n r1 N1).
     */
    fun attempt(
        revokePrefs: SharedPreferences = prefs,
        markerPrefs: SharedPreferences = prefs,
        gate: EnrolStartupGate = EnrolStartupGate(),
        swapPrefs: SharedPreferences = prefs,
    ): EnrolAttempt {
        val revoke = RevokeWiring(revokePrefs, tokens, RevocationLog { })
        val stores = EnrolStores(keys, tokens, trust, revoke, staged, PrefsSwapRecord(swapPrefs), links)
        return EnrolAttempt(port, stores, EnrolMarker(markerPrefs, gate), log)
    }

    companion object {
        const val OK = 200
        const val HOST = "enrol.invalid"
        const val ORIGIN = "https://$HOST"
        const val CODE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val PIN = "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    }
}
