// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * T1.411 (S3 I-08, I-15): the rate floor of `retryNow()` inside the facade. A call within [RETRY_NOW_FLOOR] of the
 * last call that made an attempt reads no store, opens nothing and keeps the pending wait; so a flapping network or a
 * fast tapper gets at most one attempt per floor, whatever the caller does. Fake clock, waits run by hand.
 */
class HermesLinkRetryNowFloorTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }

    @AfterEach
    fun tearDown() = rig.close()

    @Test
    fun `a second call within the floor reads nothing and keeps the wait, a call after the floor makes one attempt`() {
        repeat(REFUSALS) { rig.refuse(HTTP_SERVER_ERROR) }
        rig.link.start()
        rig.waits.awaitDelays(1)
        assertTrue(rig.link.retryNow()) // drops the start's wait
        rig.waits.awaitDelays(2)
        val reads = rig.inputReads.get()
        rig.nanos.set(FLOOR_NANOS - 1)
        assertFalse(rig.link.retryNow(), "a call inside the floor")
        Thread.sleep(SETTLE_MS)
        assertEquals(reads to 2, rig.inputReads.get() to rig.tls.server.requestCount, "the dropped call attempted")
        rig.waits.runNext() // the start's wait: dropped by the first call
        rig.waits.runNext() // the first call's wait: still current, the dropped call kept it
        awaitRequests(3)
        rig.waits.awaitDelays(3)
        rig.nanos.set(FLOOR_NANOS)
        assertTrue(rig.link.retryNow(), "a call after the floor")
        awaitRequests(4)
        assertEquals(reads + 2, rig.inputReads.get())
    }

    @Test
    fun `a dropped call never cancels a 4409 hold`() {
        rig.script {
            it.send(Frames.welcome(0))
            it.close(CLOSE_REPLACED, "")
        }
        rig.link.start()
        rig.waits.awaitDelays(1)
        assertFalse(rig.link.retryNow()) // inside the hold: no socket, the rest of the hold is armed
        assertFalse(rig.link.retryNow()) // inside the floor: dropped, the armed rest stays current
        assertEquals(2, rig.waits.delays.size)
        rig.nanos.set(TimeUnit.SECONDS.toNanos(HOLD_S))
        rig.script { it.send(Frames.welcome(0)) }
        rig.waits.runNext() // the hold wait the first call dropped
        rig.waits.runNext() // the rest of the hold
        rig.waitForHellos(2)
    }

    @Test
    fun `20 network returns in 60 s make at most one attempt per floor`() {
        repeat(REFUSALS) { rig.refuse(HTTP_SERVER_ERROR) }
        rig.link.start()
        rig.waits.awaitDelays(1)
        var made = 0
        repeat(RETURNS) { i ->
            rig.nanos.set(TimeUnit.SECONDS.toNanos(FLAP_STEP_S * i))
            val waits = rig.waits.delays.size
            if (rig.link.retryNow()) {
                made++
                rig.waits.awaitDelays(waits + 1) // its refused upgrade is decided before the next return
            }
        }
        val window = Duration.ofSeconds(FLAP_STEP_S * RETURNS)
        assertTrue(made <= window.dividedBy(RETRY_NOW_FLOOR) + 1, "$made attempts in $window")
        assertEquals(EXPECTED_FLAP_ATTEMPTS, made, "one attempt per floor: t = 0, 6, 12 ... 54 s")
        assertEquals(1 + made, rig.tls.server.requestCount)
    }

    @Test
    fun `20 taps in 2 s while reconnecting, lapsed or in a fault make at most one attempt and read once`() {
        val reconnecting = rigIn("as24") { repeat(REFUSALS) { _ -> it.refuse(HTTP_SERVER_ERROR) } }
        val lapsed = rigIn("as25") { it.refuse(HTTP_UNAUTHORIZED) }
        val fault = rigIn("as28") { it.identity = null }
        try {
            reconnecting.link.start()
            reconnecting.waits.awaitDelays(1)
            assertEquals(1 to 1, taps(reconnecting), "reconnecting")
            lapsed.link.start()
            lapsed.waitForState(LinkState.REENROL)
            Thread.sleep(SETTLE_MS)
            assertEquals(0 to 0, taps(lapsed), "lapsed: no store read at all")
            fault.link.start()
            assertTrue(fault.link.state.value.refused != null, "${fault.link.state.value}")
            assertEquals(0 to 1, taps(fault), "fault")
        } finally {
            listOf(reconnecting, lapsed, fault).forEach { runCatching { it.close() } }
        }
    }

    /** 20 `retryNow()` calls 100 ms apart, each one's attempt decided before the next: (sockets, store reads). */
    private fun taps(r: LinkRig): Pair<Int, Int> {
        val requests = r.tls.server.requestCount
        val reads = r.inputReads.get()
        repeat(RETURNS) { i ->
            r.nanos.set(TimeUnit.MILLISECONDS.toNanos(TAP_STEP_MS * i))
            val waits = r.waits.delays.size
            if (r.link.retryNow()) r.waits.awaitDelays(waits + 1)
        }
        Thread.sleep(SETTLE_MS)
        return (r.tls.server.requestCount - requests) to (r.inputReads.get() - reads)
    }

    private fun rigIn(
        name: String,
        setup: (LinkRig) -> Unit,
    ): LinkRig = LinkRig(File(dir, name).apply { mkdirs() }).also(setup)

    private fun awaitRequests(count: Int) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (rig.tls.server.requestCount < count && System.nanoTime() < until) Thread.sleep(POLL_MS)
        assertEquals(count, rig.tls.server.requestCount)
    }

    private companion object {
        const val CLOSE_REPLACED = 4409
        const val HOLD_S = 60L
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_SERVER_ERROR = 500
        const val REFUSALS = 30
        const val RETURNS = 20
        const val FLAP_STEP_S = 3L
        const val TAP_STEP_MS = 100L
        const val EXPECTED_FLAP_ATTEMPTS = 10
        const val SETTLE_MS = 300L
        const val POLL_MS = 20L
        const val WAIT_S = 5L
        val FLOOR_NANOS: Long = RETRY_NOW_FLOOR.toNanos()
    }
}
