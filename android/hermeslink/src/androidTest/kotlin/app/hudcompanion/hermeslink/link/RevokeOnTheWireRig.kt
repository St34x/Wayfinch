// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.hermeslink.enroll.EnrolEntry
import app.hudcompanion.hermeslink.identity.DeviceKeys
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.InstallResult
import app.hudcompanion.hermeslink.identity.KeyAttempt
import app.hudcompanion.hermeslink.identity.KeyLevelPolicy
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.session.HelloInfo
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.DeviceKeyManager
import app.hudcompanion.hermeslink.link.tls.DeviceTlsFixture
import app.hudcompanion.hermeslink.link.tls.LinkIdentity
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import app.hudcompanion.protocol.generated.HelloGlasses
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import java.io.File
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.X509EncodedKeySpec
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * The shared rig of the api36 wire-revocation rows (`RevokeOnTheWireInstrumentedTest`: revoked cases,
 * `RevokeOnTheWireNotRevokedInstrumentedTest`: drops that must wipe nothing, `RevokeAtTheEdgeInstrumentedTest`: the
 * answers of the real edge, see [EdgeAnswers]): a real `HermesLink` over a real TLS
 * WebSocket (MockWebServer, client certificate from the Keystore), over the PROCESS's real stores (`EnrolEntry.get`).
 * Only the planner's trust anchor (a test root) and the debuggable refusal of `LinkEntry` are replaced.
 */
@Suppress("UnnecessaryAbstractClass") // reason: the base of two test classes; abstract so no runner instantiates it
abstract class RevokeOnTheWireRig {
    protected val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    protected val entry = EnrolEntry.get(context)
    protected val fx = DeviceTlsFixture()
    protected val seen = CopyOnWriteArrayList<RecordedRequest>()
    protected val log = CopyOnWriteArrayList<String>()
    protected val links = mutableListOf<HermesLink>()
    protected val idDir = File(context.filesDir, "identity")
    protected lateinit var device: QaIdentity

    @Before
    fun setUp() {
        wipeProcessIdentity()
        fx.serve()
        device = seedIdentity("token-old")
    }

    @After
    fun tearDown() {
        links.forEach { runCatching { it.stop() } }
        runCatching { fx.server.shutdown() }
        wipeProcessIdentity()
    }

    // ---- fixtures -------------------------------------------------------------------------------------------

    protected fun wipeProcessIdentity() {
        entry.identity.tokens.wipe()
        entry.identity.serverTrust.wipe()
        QaIdentity.deleteAll()
        entry.revoke.clearAfterNewEnrolment("b".repeat(HEX))
        File(idDir, "token.bin").delete()
        File(idDir, "trust.bin").delete()
    }

    /** An enrolled phone as the enrolment leaves it: alias with certificate, token, trust record, canary. */
    protected fun seedIdentity(
        token: String,
        pins: List<String> = listOf(fx.rootPin()),
    ): QaIdentity {
        val id = QaIdentity.install(fx.deviceCa, IdentityLog { })
        check(entry.identity.tokens.save(Token(token))) { "token" }
        check(entry.identity.serverTrust.save(TrustLoad.Trusted(fx.origin(), pins))) { "trust" }
        entry.revoke.armCanary()
        return id
    }

    protected fun ours(): Set<String> {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store
            .aliases()
            .toList()
            .filter { it.startsWith("hermeslink-id-") }
            .toSet()
    }

    protected fun identityOrNull(): LinkIdentity? {
        val alias = entry.keys.activeAlias() ?: return null
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val chain = store.getCertificateChain(alias)?.map { it as X509Certificate }.orEmpty()
        val key = store.getKey(alias, null) as? PrivateKey
        return if (chain.isEmpty() || key == null) null else LinkIdentity(DeviceKeyManager(alias, chain, key))
    }

    /** [jitter] null is the production random jitter; `{ 0.0 }` makes the waits exactly 1, 2, 4 ... seconds. */
    protected fun newLink(
        welcomeSeconds: Long = 10,
        jitter: (() -> Double)? = null,
    ): HermesLink {
        val inputs = { LinkInputs(entry.identity.serverTrust.load(), entry.identity.tokens.load(), identityOrNull()) }
        val source = LinkSource(inputs, fx.planner(trustManager = DeviceTlsFixture.productionTrust(fx.serverRoot)))
        val hello = HelloInfo("0.0.0", "none", HelloGlasses("none", "none"))
        val base = jitter?.let { LinkTiming(jitter = it) } ?: LinkTiming()
        val timing = base.apply { welcomeTimeout = Duration.ofSeconds(welcomeSeconds) }
        return HermesLink(LinkParts(source, entry.revoke, hello, SessionLog { log += it }), timing).also { links += it }
    }

    private class Peer(
        private val welcome: Boolean,
        private val then: ((WebSocket) -> Unit)?,
    ) : WebSocketListener() {
        override fun onMessage(
            webSocket: WebSocket,
            text: String,
        ) {
            if (welcome && "\"type\":\"hello\"" in text) {
                webSocket.send(WELCOME)
                then?.let { act ->
                    thread(isDaemon = true) {
                        Thread.sleep(SETTLE_MS)
                        runCatching { act(webSocket) }
                    }
                }
            }
        }

        override fun onClosing(
            webSocket: WebSocket,
            code: Int,
            reason: String,
        ) {
            webSocket.close(code, null)
        }
    }

    protected fun upgrade(
        welcome: Boolean = true,
        then: ((WebSocket) -> Unit)? = null,
    ): MockResponse = MockResponse().withWebSocketUpgrade(Peer(welcome, then))

    protected fun idleUpgrade(): MockResponse = upgrade()

    /** First request gets [first]; every later one an idle, welcomed connection (proof the phone came back). */
    protected fun script(first: MockResponse) {
        val n = AtomicInteger()
        fx.server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    seen += request
                    return if (n.getAndIncrement() == 0) first else idleUpgrade()
                }
            }
    }

    // ---- edge mode: what the real front-end does (nginx, `ssl_verify_client optional`) ---------------------------

    /** Millisecond stamps of every request an edge mode served, for the backoff schedule. */
    protected val stamps = CopyOnWriteArrayList<Long>()

    /** The edge answers every request that presents [revoked] with [answer]; any other gets an idle upgrade. */
    protected fun edgeRevoking(
        revoked: X509Certificate,
        answer: () -> MockResponse,
    ) = edge { if (it.handshake?.peerCertificates?.firstOrNull() == revoked) answer() else idleUpgrade() }

    /** The edge answers every request with [answer] for [downMs] from now (any cause), then lets the phone through. */
    protected fun edgeDownFor(
        downMs: Long,
        answer: () -> MockResponse,
    ) {
        val healAt = System.nanoTime() + downMs * NANOS_PER_MS
        edge { if (System.nanoTime() < healAt) answer() else idleUpgrade() }
    }

    private fun edge(answer: (RecordedRequest) -> MockResponse) {
        fx.server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    seen += request
                    stamps += System.nanoTime() / NANOS_PER_MS
                    return answer(request)
                }
            }
    }

    /** Starts of the attempts on the backoff schedule: requests within [ATTEMPT_GAP_MS] are one attempt. */
    protected fun attemptStarts(): List<Long> =
        stamps.fold(emptyList()) { starts, t ->
            if (starts.isEmpty() || t - starts.last() >= ATTEMPT_GAP_MS) starts + t else starts
        }

    protected fun within(
        what: String,
        ms: Long = WAIT_MS,
        holds: () -> Boolean,
    ) {
        val end = System.currentTimeMillis() + ms
        while (!holds()) {
            check(System.currentTimeMillis() < end) { "never: $what; log=$log" }
            Thread.sleep(POLL_MS)
        }
    }

    protected fun intact(): List<String> =
        buildList {
            if (entry.identity.tokens.load() !is TokenLoad.Present) add("token gone")
            if (entry.identity.serverTrust.load() !is TrustLoad.Trusted) add("trust gone")
            if (entry.keys.activeAlias() != device.alias) add("alias gone/changed")
            if (entry.revoke.flag.isSet()) add("revoked flag set")
            if (!entry.enrolled()) add("reads not enrolled")
        }

    protected fun assertWiped() {
        assertEquals("token", TokenLoad.Missing, entry.identity.tokens.load())
        assertEquals("trust record", TrustLoad.Missing, entry.identity.serverTrust.load())
        assertEquals("Keystore aliases", emptySet<String>(), ours())
        assertNull("active alias", entry.keys.activeAlias())
        assertTrue("revoked flag", entry.revoke.flag.isSet())
        assertFalse("enrolled()", entry.enrolled())
        assertFalse("token file on disk", File(idDir, "token.bin").exists())
        assertFalse("trust file on disk", File(idDir, "trust.bin").exists())
    }

    protected fun notEnrolledAndQuiet(what: String) {
        assertFalse("$what: enrolled()", entry.enrolled())
        val owner = LinkEntry(context, entry, LinkEntry.Seams(entry.log, LinkTiming(), debuggable = false))
        assertNull("$what: owner link", owner.link())
        val link = newLink()
        link.start()
        Thread.sleep(SETTLE_MS * 2)
        assertEquals("$what: connections", 0, seen.size)
        assertFalse("$what: connected", link.state.value.connected)
    }

    protected fun case(
        name: String,
        first: MockResponse,
        pins: List<String>? = null,
        welcomeSeconds: Long = 10,
    ): String? {
        seen.clear()
        if (pins != null) entry.identity.serverTrust.save(TrustLoad.Trusted(fx.origin(), pins))
        script(first)
        val link = newLink(welcomeSeconds)
        link.start()
        within("$name: first request", 8_000) { seen.isNotEmpty() || pins != null }
        Thread.sleep(SETTLE_MS * 5)
        val problems = intact() + listOfNotNull("state REVOKED".takeIf { link.state.value.state == LinkState.REVOKED })
        link.stop()
        entry.identity.serverTrust.save(TrustLoad.Trusted(fx.origin(), listOf(fx.rootPin())))
        return problems.takeIf { it.isNotEmpty() }?.let { "$name -> $it" }
    }

    companion object {
        const val CLOSE_REVOKED = 4403
        const val CLOSE_INTERNAL = 1011
        const val CLOSE_SUPERSEDED = 4410
        const val HTTP_FORBIDDEN = 403
        const val HEX = 64
        const val GARBAGE = 64
        const val WAIT_MS = 15_000L
        const val RECONNECT_MS = 25_000L
        const val POLL_MS = 50L
        const val SETTLE_MS = 300L
        const val QUIET_MS = 5_000L
        const val ATTEMPT_GAP_MS = 500L
        const val NANOS_PER_MS = 1_000_000L
        const val WELCOME =
            "{\"v\":1,\"id\":\"01JABCDEFGHJKMNPQRSTVWXYZ0\",\"ts\":\"2026-10-26T10:00:00Z\",\"type\":\"welcome\"," +
                "\"body\":{\"deviceId\":\"dev-1\",\"serverTime\":\"2026-10-26T10:00:00Z\",\"lanes\":[\"assistant\"]," +
                "\"limits\":{\"maxFrame\":65536,\"maxAudioSec\":30},\"resumeFrom\":0}}"
    }
}

/**
 * The two answers of the real edge: the TLS handshake always completes (`ssl_verify_client optional`); nginx then
 * either closes with no HTTP answer (`return 444`: every failure except a revoked certificate on the `/ws` upgrade)
 * or serves a fixed `403` with the marked JSON body.
 */
object EdgeAnswers {
    /** The marked body, exactly 26 bytes, no newline. */
    const val MARKED_BODY = "{\"error\":\"device_revoked\"}"

    /** `return 444`: the request was read, the connection closes, nothing is written. */
    fun drop444(): MockResponse = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)

    /** `return 403 '...'` with `default_type application/json`: status, headers and body as nginx writes them. */
    fun forbidden403(
        contentType: String = "application/json",
        body: String = MARKED_BODY,
    ): MockResponse =
        MockResponse()
            .setStatus("HTTP/1.1 403 Forbidden")
            .setHeader("Content-Type", contentType)
            .setHeader("Connection", "close")
            .setBody(body)
            .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
}

/** A device identity made by the real `DeviceKeys` (permissive key-level policy: the emulator has no TEE). */
class QaIdentity(
    val alias: String,
    val leaf: X509Certificate,
) {
    companion object {
        private const val HOUR_MS = 3_600_000L

        private fun store(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

        fun install(
            ca: HeldCertificate,
            log: IdentityLog,
        ): QaIdentity {
            val keys = DeviceKeys(KeyLevelPolicy { true }, log)
            val key = (keys.newEnrolmentKey() as KeyAttempt.Created).key
            val public = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key.spkiDer()))
            val now = System.currentTimeMillis()
            val cert =
                HeldCertificate
                    .Builder()
                    .keyPair(public, store().getKey(key.alias, null) as PrivateKey)
                    .commonName("device")
                    .validityInterval(now - HOUR_MS, now + 24 * HOUR_MS)
                    .signedBy(ca)
                    .build()
                    .certificate
            check(keys.install(key.alias, cert.encoded) == InstallResult.INSTALLED) { "identity not installed" }
            return QaIdentity(checkNotNull(keys.activeAlias()), cert)
        }

        fun deleteAll() {
            val s = store()
            s
                .aliases()
                .toList()
                .filter { it.startsWith("hermeslink-id-") }
                .forEach(s::deleteEntry)
        }
    }
}
