// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.SealedFile
import app.hudcompanion.hermeslink.identity.Sealer
import app.hudcompanion.hermeslink.identity.ServerTrustStore
import app.hudcompanion.hermeslink.identity.SoftwareSealer
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.revoke.FakePrefs
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.LinkIdentity
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import app.hudcompanion.hermeslink.link.tls.TlsFixture
import kotlinx.coroutines.Dispatchers
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** Reconnect waits the test runs by hand, in order; [delays] is every wait the facade asked for. */
class ManualWaits : WaitScheduler {
    val delays = CopyOnWriteArrayList<Duration>()
    private val tasks = LinkedBlockingQueue<Runnable>()

    override fun after(
        delay: Duration,
        task: Runnable,
    ) {
        delays.add(delay)
        tasks.add(task)
    }

    /** Runs the next wait's task; fails after 5 s instead of hanging. */
    fun runNext() = checkNotNull(tasks.poll(WAIT_SECONDS, TimeUnit.SECONDS)) { "no wait scheduled" }.run()

    fun pending(): Int = tasks.size

    /** Waits until the facade has asked for [count] waits. */
    fun awaitDelays(count: Int) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        while (delays.size < count && System.nanoTime() < until) Thread.sleep(POLL_MS)
        check(delays.size >= count) { "waits ${delays.size} < $count" }
    }
}

/**
 * The rig's options: the sealers (a second rig over the same directory and sealers with [enrol] false is a new
 * process, R12), the session's `welcome` timeout and the backoff's jitter.
 */
data class RigSetup(
    val token: Sealer = SoftwareSealer(),
    val trust: Sealer = SoftwareSealer(),
    val enrol: Boolean = true,
    val welcomeTimeout: Duration = Duration.ofSeconds(DEFAULT_WELCOME_S),
    val jitter: Double = 0.0,
    val prefs: FakePrefs = FakePrefs(),
)

/** A [HermesLink] over the real token and trust stores (software sealer), the TLS MockWebServer and a fake clock. */
class LinkRig(
    private val dir: File,
    now: Instant = Instant.now(),
    scheduler: WaitScheduler? = null,
    keys: RigSetup = RigSetup(),
) {
    val tls = TlsFixture()
    val prefs = keys.prefs
    val waits = ManualWaits()
    val nanos = AtomicLong()
    private val log = IdentityLog { }
    val tokens = TokenStore(SealedFile(File(dir, "token.bin"), keys.token, log, "token"))
    val trust = ServerTrustStore(SealedFile(File(dir, "trust.bin"), keys.trust, log, "trust"), log)

    /** Every line of the session log and the revocation log (SAT-PL-65 capture over the facade). */
    val logLines = CopyOnWriteArrayList<String>()
    val wiring = RevokeWiring(prefs.prefs, tokens, RevocationLog { logLines.add(it) })
    val hellos = CopyOnWriteArrayList<String>()

    /** The identity the stores hand the planner; null is `DeviceKeys.activeAlias()` returning null. */
    @Volatile
    var identity: LinkIdentity? = null

    /** Runs on the attempt's thread before the stores are read (a seam for the stop-race test). */
    @Volatile
    var beforeInputs: () -> Unit = {}

    /** How often the stores were read for a plan (SEC SF-9: a refused tap reads nothing). */
    val inputReads = AtomicInteger()
    val link: HermesLink

    init {
        tls.serve()
        if (keys.enrol) {
            wiring.armCanary() // enrolment (T1.23e) arms the canary before it stores the token
            tokens.save(tls.token)
            trust.save(TrustLoad.Trusted(tls.origin(tls.server), listOf(tls.rootPin())))
        }
        identity = tls.identity()
        val inputs = {
            beforeInputs()
            inputReads.incrementAndGet()
            LinkInputs(trust.load(), tokens.load(), identity)
        }
        val parts =
            LinkParts(
                LinkSource(inputs, tls.planner(now)),
                wiring,
                Frames.hello,
                SessionLog { logLines.add(it) },
            )
        val timing =
            LinkTiming(nanos::get, { keys.jitter }, scheduler ?: waits, Dispatchers.Default).also {
                it.welcomeTimeout = keys.welcomeTimeout
            }
        link = HermesLink(parts, timing)
    }

    fun refuse(
        status: Int,
        vararg headers: Pair<String, String>,
        body: String = "",
    ) {
        val response = MockResponse().setResponseCode(status).setBody(body)
        headers.forEach { (name, value) -> response.setHeader(name, value) }
        tls.server.enqueue(response)
    }

    /** The marked `403` that is the revocation signal. */
    fun revoke() = refuse(403, "Content-Type" to "application/json", body = """{"error":"device_revoked"}""")

    /** Queues one WebSocket upgrade; [onHello] runs on the server for the phone's `hello`, whose text is kept. */
    fun script(onHello: (WebSocket) -> Unit) {
        val listener =
            object : WebSocketListener() {
                override fun onMessage(
                    webSocket: WebSocket,
                    text: String,
                ) {
                    if ("\"type\":\"hello\"" in text) {
                        hellos.add(text)
                        onHello(webSocket)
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
        tls.server.enqueue(MockResponse().withWebSocketUpgrade(listener))
    }

    fun waitForHellos(count: Int) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        while (hellos.size < count && System.nanoTime() < until) Thread.sleep(POLL_MS)
        check(hellos.size >= count) { "hellos ${hellos.size} < $count" }
    }

    /** Overwrites the trust record with bytes that do not open, so it loads `Unreadable`. */
    fun damageTrust() = File(dir, "trust.bin").writeBytes(ByteArray(DAMAGED))

    fun waitForState(wanted: LinkState) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        while (link.state.value.state != wanted && System.nanoTime() < until) Thread.sleep(POLL_MS)
        check(link.state.value.state == wanted) { "state ${link.state.value} not $wanted" }
    }

    /**
     * [HermesLink.stop] on a daemon thread, bounded (T1.24h): a `stop()` that blocks fails the test with the blocked
     * thread's frames instead of hanging the module run. A deadlock on the session's lock (a step-1 hook that waits
     * for the close it launched, under a connection end that holds that lock) blocks every later `stop()` for good.
     */
    fun stopWithin() {
        val stopper = thread(isDaemon = true, name = "rig-stop") { link.stop() }
        stopper.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS))
        check(!stopper.isAlive) {
            val frames = stopper.stackTrace.take(STACK_FRAMES).joinToString(" <- ")
            "link.stop() still blocked after $WAIT_SECONDS s (a deadlock on the session's lock?) at $frames"
        }
    }

    /** The tear-down: [stopWithin], then the server is shut down even when the stop failed. */
    fun close() {
        val stopped = runCatching { stopWithin() }
        tls.server.shutdown()
        stopped.getOrThrow()
    }
}

private const val WAIT_SECONDS = 5L
private const val STACK_FRAMES = 6
private const val DEFAULT_WELCOME_S = 10L
private const val POLL_MS = 20L
private const val DAMAGED = 40
