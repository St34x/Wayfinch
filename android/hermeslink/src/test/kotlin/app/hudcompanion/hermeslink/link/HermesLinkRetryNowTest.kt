// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.session.SessionIo
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import kotlinx.coroutines.Dispatchers
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * T1.411: `retryNow()` never touches a live or opening connection and never reads the stores in a state that allows
 * no automatic attempt; the OPEN re-arm asks the session whether a connection is live (no counter that can drift); a
 * failing log line never ends the retry chain. Fake clock, waits run by hand.
 */
class HermesLinkRetryNowTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }
    private val extra = mutableListOf<HermesLink>()

    /** The log of the facades [link] builds. */
    private val lines = CopyOnWriteArrayList<String>()

    @AfterEach
    fun tearDown() {
        extra.forEach { link -> thread(isDaemon = true, name = "retry-now-stop") { link.stop() }.join(STOP_MS) }
        rig.close()
    }

    @Test
    fun `while connected retryNow reads nothing and keeps the status, the pending waits and the up time`() {
        val server = AtomicReference<WebSocket>()
        rig.refuse(HTTP_SERVER_ERROR)
        rig.script {
            server.set(it)
            it.send(Frames.welcome(0))
        }
        rig.link.start()
        rig.waits.awaitDelays(1)
        rig.waits.runNext()
        awaitTrue("never connected") { rig.link.state.value.connected }
        val reads = rig.inputReads.get()
        rig.nanos.set(TimeUnit.SECONDS.toNanos(UP_S)) // up for 61 s: the next drop resets the step
        rig.identity = null // a read now would refuse the plan and show "down" on a working link
        assertFalse(rig.link.retryNow())
        assertEquals(reads, rig.inputReads.get(), "retryNow read the stores while connected")
        assertTrue(rig.link.state.value.connected, "${rig.link.state.value}")
        assertEquals(0, rig.waits.pending(), "retryNow armed a wait while connected")
        assertTrue(rig.logLines.none { it.startsWith("link: rearm") }, "${rig.logLines}")
        server.get().close(CLOSE_SERVER_ERROR, "")
        rig.waits.awaitDelays(2)
        assertEquals(Duration.ofSeconds(1), rig.waits.delays[1], "the 60 s step reset was lost")
    }

    @Test
    fun `while a socket is open but not yet welcomed retryNow reads and opens nothing`() {
        rig.script { } // the hello arrives, no welcome
        rig.link.start()
        rig.waitForHellos(1)
        val reads = rig.inputReads.get()
        assertFalse(rig.link.retryNow())
        Thread.sleep(SETTLE_MS)
        assertEquals(reads to 1, rig.inputReads.get() to rig.tls.server.requestCount)
        assertEquals(0, rig.waits.pending())
    }

    @Test
    fun `in REENROL, UPDATE_APP and REVOKED retryNow reads, builds and arms nothing`() {
        val reenrol = rigIn("reenrol") { it.refuse(HTTP_UNAUTHORIZED) }
        val update =
            rigIn("update") { r ->
                r.script {
                    it.send(Frames.welcome(0))
                    it.close(CLOSE_UNSUPPORTED_VERSION, "")
                }
            }
        val revoked = rigIn("revoked") { it.revoke() }
        try {
            listOf(reenrol to LinkState.REENROL, update to LinkState.UPDATE_APP, revoked to LinkState.REVOKED)
                .forEach { (r, state) ->
                    r.link.start()
                    r.waitForState(state)
                    Thread.sleep(SETTLE_MS) // the connection's end has been handed on
                    val reads = r.inputReads.get()
                    assertFalse(r.link.retryNow(), "$state")
                    assertEquals(reads, r.inputReads.get(), "$state: the stores were read")
                    assertEquals(1 to 0, r.tls.server.requestCount to r.waits.pending(), "$state")
                }
        } finally {
            listOf(reenrol, update, revoked).forEach { runCatching { it.close() } }
        }
    }

    @Test
    fun `an OkHttp failure inside open does not disable the OPEN re-arm`() {
        val failFirst = AtomicBoolean(true)
        val io =
            SessionIo(open = { plan, listener ->
                if (failFirst.getAndSet(false)) {
                    DeadSocket(plan.request).also { listener.onFailure(it, IOException("executor rejected"), null) }
                } else {
                    plan.client.newWebSocket(plan.request, listener)
                }
            })
        val nanos = EdgeClock()
        val waits = ManualWaits()
        val link = link(waits, nanos, io = io)
        rig.script {
            it.send(Frames.welcome(0))
            it.close(CLOSE_REPLACED, "")
        }
        link.start() // the failure is decided on this thread, before `open` returns
        waits.awaitDelays(1)
        assertEquals(Duration.ofSeconds(1), waits.delays[0])
        waits.runNext() // the real socket: welcome, then 4409
        waits.awaitDelays(2)
        assertEquals(Duration.ofSeconds(HOLD_S), waits.delays[1])
        nanos.edge(TimeUnit.SECONDS.toNanos(HOLD_S)) // mayConnect() sees the hold, holdLeft() right after sees none
        waits.runNext()
        assertEquals(1, rig.tls.server.requestCount, "the edge read did not refuse the attempt")
        assertEquals(1, waits.pending(), "no wait after a refused open with nothing live: the loop ended silently")
        assertEquals(1, lines.count { it == "link: rearm open" }, "$lines")
    }

    @Test
    fun `a log line that throws in the re-arm still arms the next wait and never reaches the caller`() {
        val waits = ManualWaits()
        val log = SessionLog { check(!it.startsWith("link: rearm")) { "log down" } }
        val link = link(waits, EdgeClock(), log = log)
        rig.identity = null // the planner refuses: the PLAN re-arm logs
        link.start()
        assertEquals(listOf(Duration.ofSeconds(1)), waits.delays.toList(), "the failing log ended the retry chain")
        assertEquals(1, waits.pending())
    }

    /** A second facade over the rig's stores and server, with its own clock, waits, log and socket seams. */
    private fun link(
        waits: ManualWaits,
        nanos: EdgeClock,
        io: SessionIo = SessionIo(),
        log: SessionLog = SessionLog { lines.add(it) },
    ): HermesLink {
        val inputs = { LinkInputs(rig.trust.load(), rig.tokens.load(), rig.identity) }
        val wiring = RevokeWiring(rig.prefs.prefs, rig.tokens, RevocationLog { })
        val parts = LinkParts(LinkSource(inputs, rig.tls.planner()), wiring, Frames.hello, log)
        val timing = LinkTiming(nanos::read, { 0.0 }, waits, Dispatchers.Default).also { it.sessionIo = io }
        return HermesLink(parts, timing).also { extra += it }
    }

    private fun rigIn(
        name: String,
        setup: (LinkRig) -> Unit,
    ): LinkRig = LinkRig(File(dir, name).apply { mkdirs() }).also(setup)

    private fun awaitTrue(
        what: String,
        condition: () -> Boolean,
    ) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (!condition() && System.nanoTime() < until) Thread.sleep(POLL_MS)
        check(condition()) { what }
    }

    private companion object {
        const val CLOSE_REPLACED = 4409
        const val CLOSE_UNSUPPORTED_VERSION = 4400
        const val CLOSE_SERVER_ERROR = 1011
        const val HOLD_S = 60L
        const val UP_S = 61L
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_SERVER_ERROR = 500
        const val SETTLE_MS = 300L
        const val STOP_MS = 5_000L
        const val POLL_MS = 20L
        const val WAIT_S = 5L
    }
}

/** A fake clock frozen at its base; after [edge] its next read only is one nanosecond before the given time. */
private class EdgeClock {
    @Volatile
    private var base = 0L
    private val early = AtomicBoolean(false)

    fun edge(at: Long) {
        base = at
        early.set(true)
    }

    fun read(): Long = if (early.compareAndSet(true, false)) base - 1 else base
}

/** The socket OkHttp hands back when it failed before any byte went out (executor rejected): it sends nothing. */
private class DeadSocket(
    private val request: Request,
) : WebSocket {
    override fun request(): Request = request

    override fun queueSize(): Long = 0

    override fun send(text: String): Boolean = false

    override fun send(bytes: ByteString): Boolean = false

    override fun close(
        code: Int,
        reason: String?,
    ): Boolean = false

    override fun cancel() = Unit
}
