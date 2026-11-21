// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.session.Frames
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * SF1 facade row (T1.24g carry, REV SF-2 of the T1.24h gate): a `4409` hold ends at 60 s of the facade's fake
 * `nanos` only; the wait comes from `max(onDropped(), atLeast)` (SF2 (c)). The reconnect wait is run by hand at the
 * time each test sets, so the attempt is refused at 59.999 s and made at 60 s. Also SF2 rows (a) and (c) for a second
 * `4410` within 60 s of its `welcome` (REV SF-3 of the T1.24h gate).
 */
class HermesLinkHoldTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    private fun closeWith4409() {
        rig.script {
            it.send(Frames.welcome(0))
            it.close(CLOSE_REPLACED, "")
        }
        rig.script { it.send(Frames.welcome(0)) }
        rig.link.start()
        rig.waits.awaitDelays(1)
        assertEquals(Duration.ofSeconds(HOLD_S), rig.waits.delays[0], "max(onDropped(), atLeast = 60 s)")
    }

    @Test
    fun `a 4409 hold refuses the attempt at 59_999 s of nanos`() {
        closeWith4409()
        rig.nanos.set(TimeUnit.SECONDS.toNanos(HOLD_S) - TimeUnit.MILLISECONDS.toNanos(1))
        rig.waits.runNext()
        Thread.sleep(SETTLE_MS)
        assertEquals(1, rig.tls.server.requestCount, "no attempt inside the hold")
        assertEquals(1, rig.hellos.size)
    }

    @Test
    fun `a 4409 hold ends at 60 s of nanos`() {
        closeWith4409()
        rig.nanos.set(TimeUnit.SECONDS.toNanos(HOLD_S))
        rig.waits.runNext()
        rig.waitForHellos(2)
        assertEquals(2, rig.tls.server.requestCount)
    }

    @Test
    fun `a second 4410 within 60 s of its welcome waits on the backoff, never zero - SF2 a then c`() {
        rig.script {
            it.send(Frames.welcome(0))
            it.close(CLOSE_SUPERSEDED, "")
        }
        rig.script {
            it.send(Frames.welcome(0))
            it.close(CLOSE_SUPERSEDED, "")
        }
        rig.link.start()
        rig.waits.awaitDelays(1)
        assertEquals(Duration.ZERO, rig.waits.delays[0], "the first 4410 is immediate (onSuperseded)")
        rig.waits.runNext()
        rig.waits.awaitDelays(2)
        val second = rig.waits.delays[1]
        assertTrue(second >= Duration.ofSeconds(1), "the second one is Backoff: onDropped, not zero: $second")
    }

    private companion object {
        const val CLOSE_REPLACED = 4409
        const val CLOSE_SUPERSEDED = 4410
        const val HOLD_S = 60L
        const val SETTLE_MS = 1000L
    }
}
