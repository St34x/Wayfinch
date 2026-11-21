// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.link.backoff.ReconnectBackoff
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.hermeslink.link.state.LinkCodes
import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.state.MARKED
import app.hudcompanion.hermeslink.link.state.upgrade
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * T1.375 (rule L6, matrix E18/E90): while the link is started and its state allows automatic attempts, every attempt
 * that makes no socket arms the next backoff wait (fake clock, waits run by hand), and `retryNow()` makes one attempt
 * that still honours holds, `REENROL` and `REVOKED`.
 */
class HermesLinkNoSilentEndTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }
    private val extra = mutableListOf<HermesLink>()

    @AfterEach
    fun tearDown() {
        extra.forEach { link -> thread(isDaemon = true, name = "no-silent-stop") { link.stop() }.join(STOP_MS) }
        rig.close()
    }

    private fun welcomeNext() = rig.script { it.send(Frames.welcome(0)) }

    @Test
    fun `a refused plan arms the next backoff wait, logs it and the retry connects`() {
        val identity = rig.identity
        rig.identity = null // the planner refuses: no identity
        rig.link.start()
        assertEquals(1, rig.waits.pending(), "the refused plan armed no wait")
        assertEquals(Duration.ofSeconds(1), rig.waits.delays[0])
        assertTrue("link: rearm plan" in rig.logLines, "${rig.logLines}")
        val shown = rig.link.state.value
        assertTrue(shown.refused != null && shown.started, "$shown")
        rig.identity = identity
        welcomeNext()
        rig.waits.runNext()
        rig.waitForHellos(1)
    }

    @Test
    fun `a token or trust read that throws arms the next wait, step by step, and never reaches the caller`() {
        val throwing = AtomicBoolean(true)
        rig.beforeInputs = { check(!throwing.get()) { "store read failed" } }
        rig.link.start() // the first attempt runs on the caller's thread: no throw here
        rig.waits.runNext()
        assertEquals(listOf(Duration.ofSeconds(1), Duration.ofSeconds(2)), rig.waits.delays.toList())
        assertTrue("link: rearm thrown" in rig.logLines, "${rig.logLines}")
        assertTrue(rig.logLines.none { "store read failed" in it }, "the exception text reached the log")
        throwing.set(false)
        welcomeNext()
        rig.waits.runNext()
        rig.waitForHellos(1)
        assertEquals(1, rig.inputReads.get(), "the two throwing reads never completed")
    }

    @Test
    fun `open with no socket, no hold left and no live connection arms the next wait`() {
        val nanos = HoldEdgeNanos()
        val waits = ManualWaits()
        val link = link(nanos, waits)
        rig.script {
            it.send(Frames.welcome(0))
            it.close(CLOSE_REPLACED, "")
        }
        link.start()
        waits.awaitDelays(1)
        assertEquals(Duration.ofSeconds(HOLD_S), waits.delays[0])
        nanos.edge(TimeUnit.SECONDS.toNanos(HOLD_S)) // mayConnect() sees the hold, holdLeft() right after sees none
        waits.runNext()
        assertEquals(1, rig.tls.server.requestCount, "the edge read did not refuse the attempt")
        assertEquals(1, waits.pending(), "open made no socket and no wait was armed: the loop ended silently")
        welcomeNext()
        waits.runNext()
        rig.waitForHellos(2)
    }

    @Test
    fun `an attempt that throws inside the real executor arms the next wait`() {
        val real = LinkRig(File(dir, "real").apply { mkdirs() }, scheduler = LinkTiming().waits)
        try {
            val reads = AtomicInteger()
            real.beforeInputs = { check(reads.incrementAndGet() != 2) { "keystore busy" } }
            real.refuse(HTTP_SERVER_ERROR) // the first attempt: a refused upgrade, so the second runs in the executor
            real.script { it.send(Frames.welcome(0)) }
            real.link.start()
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(REAL_WAIT_S)
            while (real.hellos.isEmpty() && System.nanoTime() < until) Thread.sleep(POLL_MS)
            assertEquals(1, real.hellos.size, "the throw in the executor ended the loop: ${real.logLines}")
            assertTrue("link: rearm thrown" in real.logLines, "${real.logLines}")
        } finally {
            real.close()
        }
    }

    @Test
    fun `only REVOKED, UPDATE_APP and REENROL end automatic attempts, over every LinkCodes row`() {
        val ending = setOf(LinkState.REVOKED, LinkState.UPDATE_APP, LinkState.REENROL)
        rows().forEach { (name, event) ->
            val decision = LinkCodes.decide(event)
            val wait = ReconnectBackoff({ Instant.EPOCH }, { 0.0 }).waitFor(decision, event)
            assertEquals(decision.state in ending, wait == null, "$name -> $decision")
        }
        assertEquals(ending, rows().mapNotNull { LinkCodes.decide(it.second).state }.filter { it in ending }.toSet())
        assertEquals(ending, NO_AUTOMATIC)
    }

    @Test
    fun `retryNow drops the pending wait and makes one attempt now`() {
        assertFalse(rig.link.retryNow(), "not started: nothing")
        assertEquals(0, rig.inputReads.get())
        rig.refuse(HTTP_SERVER_ERROR)
        rig.link.start()
        rig.waits.awaitDelays(1)
        welcomeNext()
        assertTrue(rig.link.retryNow())
        rig.waitForHellos(1)
        rig.waits.runNext() // the dropped wait: a stale epoch, nothing read, no attempt
        Thread.sleep(SETTLE_MS)
        assertEquals(2 to 2, rig.inputReads.get() to rig.tls.server.requestCount)
    }

    @Test
    fun `retryNow makes no attempt during a 4409 hold and arms the rest of it`() {
        rig.script {
            it.send(Frames.welcome(0))
            it.close(CLOSE_REPLACED, "")
        }
        rig.link.start()
        rig.waits.awaitDelays(1)
        assertFalse(rig.link.retryNow())
        assertEquals(1, rig.tls.server.requestCount, "an attempt inside the hold")
        assertEquals(listOf(Duration.ofSeconds(HOLD_S), Duration.ofSeconds(HOLD_S)), rig.waits.delays.toList())
        rig.nanos.set(TimeUnit.SECONDS.toNanos(HOLD_S))
        welcomeNext()
        rig.waits.runNext() // the wait retryNow dropped
        Thread.sleep(SETTLE_MS)
        assertEquals(1, rig.tls.server.requestCount, "the dropped wait made an attempt")
        rig.waits.runNext() // the rest of the hold, armed by retryNow
        rig.waitForHellos(2)
    }

    @Test
    fun `retryNow after REVOKED reads nothing and after REENROL opens nothing and arms nothing`() {
        rig.revoke()
        rig.link.start()
        rig.waitForState(LinkState.REVOKED)
        val reads = rig.inputReads.get()
        assertFalse(rig.link.retryNow())
        assertEquals(reads to 1, rig.inputReads.get() to rig.tls.server.requestCount)
        assertFalse(rig.link.state.value.started, "a revoked link still says started")

        val other = LinkRig(File(dir, "reenrol").apply { mkdirs() })
        try {
            other.refuse(HTTP_UNAUTHORIZED)
            other.link.start()
            other.waitForState(LinkState.REENROL)
            assertFalse(other.link.retryNow())
            Thread.sleep(SETTLE_MS)
            assertEquals(1 to 0, other.tls.server.requestCount to other.waits.pending())
        } finally {
            other.close()
        }
    }

    @Test
    fun `the status says started from start to stop`() {
        assertFalse(rig.link.state.value.started)
        rig.refuse(HTTP_SERVER_ERROR)
        rig.link.start()
        rig.waits.awaitDelays(1)
        assertTrue(rig.link.state.value.started, "${rig.link.state.value}")
        rig.stopWithin()
        assertFalse(rig.link.state.value.started, "${rig.link.state.value}")
    }

    /** A second facade over the rig's stores and server, with its own clock and waits (one wiring per facade). */
    private fun link(
        nanos: HoldEdgeNanos,
        waits: ManualWaits,
    ): HermesLink {
        val inputs = { LinkInputs(rig.trust.load(), rig.tokens.load(), rig.identity) }
        val wiring = RevokeWiring(rig.prefs.prefs, rig.tokens, RevocationLog { })
        val parts = LinkParts(LinkSource(inputs, rig.tls.planner()), wiring, Frames.hello, SessionLog { })
        return HermesLink(parts, LinkTiming(nanos::read, { 0.0 }, waits, Dispatchers.Default)).also { extra += it }
    }

    /** Every row of the `LinkCodes` table, named. */
    private fun rows(): List<Pair<String, LinkEvent>> =
        listOf("lost" to LinkEvent.Lost) +
            CLOSES.map { "close $it" to LinkEvent.Closed(it) } +
            listOf(
                "401" to upgrade(HTTP_UNAUTHORIZED),
                "403 marked" to upgrade(HTTP_FORBIDDEN, MARKED),
                "403 unmarked" to upgrade(HTTP_FORBIDDEN, "<html>403</html>", "text/html"),
                "429" to upgrade(HTTP_TOO_MANY, retryAfter = "30"),
                "503" to upgrade(HTTP_UNAVAILABLE),
                "500" to upgrade(HTTP_SERVER_ERROR),
                "404" to upgrade(HTTP_NOT_FOUND),
            )

    private companion object {
        const val CLOSE_REPLACED = 4409
        const val HOLD_S = 60L
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_NOT_FOUND = 404
        const val HTTP_TOO_MANY = 429
        const val HTTP_SERVER_ERROR = 500
        const val HTTP_UNAVAILABLE = 503
        const val SETTLE_MS = 500L
        const val STOP_MS = 5_000L
        const val POLL_MS = 20L
        const val REAL_WAIT_S = 15L
        val CLOSES = listOf(1000, 1001, 1006, 1008, 1011, 4000, 4400, 4401, 4403, 4409, 4410, 4999)
    }
}

/** A fake clock frozen at its base; after [edge] its next read only is one nanosecond before the given time. */
private class HoldEdgeNanos {
    @Volatile
    private var base = 0L
    private val early = AtomicBoolean(false)

    fun edge(at: Long) {
        base = at
        early.set(true)
    }

    fun read(): Long = if (early.compareAndSet(true, false)) base - 1 else base
}
