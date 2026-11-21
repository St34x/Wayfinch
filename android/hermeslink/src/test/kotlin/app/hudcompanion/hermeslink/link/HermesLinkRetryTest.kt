// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * T1.24h, item 6 (REV SF-12): an automatic attempt that `open` refuses inside a hold retries once after
 * the rest of the hold and at least 1 s; in a state that allows no automatic attempt it retries never and shows the
 * state. Fake `nanos`, `ManualWaits`, the MockWebServer request count as the connect count.
 */
class HermesLinkRetryTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    private fun at(seconds: Long) = rig.nanos.set(TimeUnit.SECONDS.toNanos(seconds))

    /** `Closed(4409)` at t0: the hold's wait (60 s) is scheduled and left pending. */
    private fun replacedAtT0() {
        rig.script {
            it.send(Frames.welcome(0))
            it.close(CLOSE_REPLACED, "")
        }
        rig.link.start()
        rig.waits.awaitDelays(1)
    }

    @Test
    fun `stop and start inside a 4409 hold - zero connects, one wait of the rest, one connect when it runs`() {
        replacedAtT0()
        at(STOP_AT_S)
        rig.stopWithin()
        at(START_AT_S)
        rig.link.start()
        rig.waits.awaitDelays(2)
        assertEquals(1, rig.tls.server.requestCount, "zero connects inside the hold")
        assertEquals(Duration.ofSeconds(HOLD_S - START_AT_S), rig.waits.delays[1])
        rig.script { it.send(Frames.welcome(0)) }
        at(HOLD_S)
        rig.waits.runNext() // the stale wait of the stopped epoch: nothing
        rig.waits.runNext() // the retry
        rig.waitForHellos(2)
        assertEquals(2, rig.tls.server.requestCount)
    }

    @Test
    fun `a hold with 1 ms left retries after 1 s`() {
        replacedAtT0()
        rig.stopWithin()
        rig.nanos.set(TimeUnit.SECONDS.toNanos(HOLD_S) - TimeUnit.MILLISECONDS.toNanos(1))
        rig.link.start()
        rig.waits.awaitDelays(2)
        assertEquals(Duration.ofSeconds(1), rig.waits.delays[1])
    }

    @Test
    fun `stop and start in REENROL - no wait, status REENROL`() {
        rig.script { it.close(CLOSE_UNAUTHORIZED, "") }
        rig.link.start()
        rig.waitForState(LinkState.REENROL)
        rig.stopWithin()
        rig.link.start()
        Thread.sleep(SETTLE_MS)
        assertEquals(0, rig.waits.pending(), "no retry in REENROL")
        assertEquals(LinkState.REENROL, rig.link.state.value.state)
        assertEquals(1, rig.tls.server.requestCount)
    }

    private companion object {
        const val CLOSE_REPLACED = 4409
        const val CLOSE_UNAUTHORIZED = 4401
        const val HOLD_S = 60L
        const val STOP_AT_S = 10L
        const val START_AT_S = 30L
        const val SETTLE_MS = 500L
    }
}
