// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.state.LinkState
import okhttp3.WebSocket
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The backoff step through the facade (jitter 0, fake `nanos`, `ManualWaits`): `stop()` then `start()` keeps the
 * step and ends the up-time chain (SEC SF-7 (d)); the 60 s reset counts the facade's `nanos`, not the wall clock (REV
 * SF-2). A drop is a server `Closed(1001)`, which `LinkStates` answers with `Backoff` (the `onDropped` wait).
 */
class HermesLinkStepTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }
    private val sockets = LinkedBlockingQueue<WebSocket>()

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    private fun at(seconds: Long) = rig.nanos.set(TimeUnit.SECONDS.toNanos(seconds))

    /** A connection that gets its `welcome` and is dropped at once. */
    private fun dropAtOnce() =
        rig.script {
            it.send(Frames.welcome(0))
            it.close(CLOSE_GOING_AWAY, "")
        }

    /** A connection that gets its `welcome` and stays; the test ends it through [sockets]. */
    private fun stay() =
        rig.script {
            sockets.add(it)
            it.send(Frames.welcome(0))
        }

    private fun awaitConnected() {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (!rig.link.state.value.connected && System.nanoTime() < until) Thread.sleep(POLL_MS)
        check(rig.link.state.value.connected) { "not connected: ${rig.link.state.value}" }
    }

    private fun server(): WebSocket = checkNotNull(sockets.poll(WAIT_S, TimeUnit.SECONDS)) { "no connection" }

    @Test
    fun `SF-7 d stop and start keep the step - the drop after them waits 4 s, not 1 s`() {
        dropAtOnce()
        dropAtOnce()
        stay()
        rig.link.start()
        rig.waits.awaitDelays(1)
        rig.waits.runNext()
        rig.waits.awaitDelays(2)
        assertEquals(listOf(Duration.ofSeconds(1), Duration.ofSeconds(2)), rig.waits.delays.toList())
        rig.waits.runNext()
        awaitConnected()
        at(UP_S)
        server().close(CLOSE_SUPERSEDED, "")
        rig.waits.awaitDelays(DELAYS_AFTER_4410)
        assertEquals(Duration.ZERO, rig.waits.delays[2], "4410: onSuperseded")
        rig.stopWithin()
        dropAtOnce()
        rig.link.start()
        rig.waits.awaitDelays(DELAYS_AFTER_RESTART)
        assertEquals(Duration.ofSeconds(STEP_3_S), rig.waits.delays.last(), "the next step: ${rig.waits.delays}")
    }

    @Test
    fun `SF-2 a drop after 60 s of nanos up resets the wait to 1 s`() {
        assertEquals(Duration.ofSeconds(1), dropAfterUp(RESET_S))
    }

    @Test
    fun `SF-2 a drop after 59 s of nanos up waits the next step`() {
        assertEquals(Duration.ofSeconds(2), dropAfterUp(RESET_S - 1))
    }

    @Test
    fun `SF-7 c Lost and Closed 1001 wait on onDropped - 1 s, then 2 s`() {
        rig.script {
            it.send(Frames.welcome(0))
            it.cancel()
        }
        dropAtOnce()
        rig.link.start()
        rig.waits.awaitDelays(1)
        rig.waits.runNext()
        rig.waits.awaitDelays(2)
        assertEquals(listOf(Duration.ofSeconds(1), Duration.ofSeconds(2)), rig.waits.delays.toList())
    }

    @Test
    fun `SF-7 d 4401 schedules no wait and connects nothing for 10 min of nanos`() {
        noWaitAfter(CLOSE_UNAUTHORIZED, LinkState.REENROL)
    }

    @Test
    fun `SF-7 d 4400 schedules no wait and connects nothing for 10 min of nanos`() {
        noWaitAfter(CLOSE_UNSUPPORTED_VERSION, LinkState.UPDATE_APP)
    }

    private fun noWaitAfter(
        code: Int,
        state: LinkState,
    ) {
        rig.script {
            it.send(Frames.welcome(0))
            it.close(code, "")
        }
        rig.link.start()
        rig.waitForState(state)
        at(TEN_MIN_S)
        Thread.sleep(SETTLE_MS)
        assertEquals(emptyList<Duration>(), rig.waits.delays.toList())
        assertEquals(0, rig.waits.pending())
        assertEquals(1, rig.tls.server.requestCount)
    }

    /** One drop at once (1 s, step 2), then a connection up for [seconds] of `nanos`: the wait after its drop. */
    private fun dropAfterUp(seconds: Long): Duration {
        dropAtOnce()
        stay()
        rig.link.start()
        rig.waits.awaitDelays(1)
        assertEquals(Duration.ofSeconds(1), rig.waits.delays[0])
        rig.waits.runNext()
        awaitConnected()
        at(seconds)
        server().close(CLOSE_GOING_AWAY, "")
        rig.waits.awaitDelays(2)
        return rig.waits.delays[1]
    }

    private companion object {
        const val CLOSE_GOING_AWAY = 1001
        const val CLOSE_UNSUPPORTED_VERSION = 4400
        const val CLOSE_UNAUTHORIZED = 4401
        const val CLOSE_SUPERSEDED = 4410
        const val TEN_MIN_S = 600L
        const val SETTLE_MS = 500L
        const val UP_S = 61L
        const val RESET_S = 60L
        const val STEP_3_S = 4L
        const val DELAYS_AFTER_4410 = 3
        const val DELAYS_AFTER_RESTART = 4
        const val WAIT_S = 5L
        const val POLL_MS = 20L
    }
}
