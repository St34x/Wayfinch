// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.backoff.ZoneBucket
import app.hudcompanion.hermeslink.link.session.Frames
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * SEC SF-7 (c), the zone row through the facade: a server that welcomes and closes every connection with `4410`, for
 * 10 minutes of fake `nanos`, against the [ZoneBucket] model of `glasses_ws_fp` (30 a minute, burst 10), with jitter
 * 0.0 and 1.0. The waits are the ones the facade schedules (`ManualWaits`); no backoff seam.
 */
class HermesLinkZoneTest {
    @TempDir
    lateinit var dir: File

    private var rig: LinkRig? = null

    @AfterEach
    fun tearDown() {
        rig?.close()
    }

    @Test
    fun `a 4410 loop for 10 min of nanos is never rejected by the zone - jitter 0`() {
        assertNeverRejected(tenMinutes(0.0))
    }

    @Test
    fun `a 4410 loop for 10 min of nanos is never rejected by the zone - jitter 1`() {
        assertNeverRejected(tenMinutes(1.0))
    }

    private fun assertNeverRejected(zone: ZoneBucket) {
        assertEquals(0, zone.rejected, "rejected by the zone (taken ${zone.taken})")
        assertTrue(zone.taken >= MIN_ATTEMPTS, "only ${zone.taken} attempts, the loop did not run")
    }

    private fun superseded(fx: LinkRig) =
        fx.script {
            it.send(Frames.welcome(0))
            it.close(CLOSE_SUPERSEDED, "")
        }

    /** Each attempt is one take at the zone; the next one comes after the wait the facade scheduled. */
    private fun tenMinutes(jitter: Double): ZoneBucket {
        val fx = LinkRig(dir, keys = RigSetup(jitter = jitter)).also { rig = it }
        val zone = ZoneBucket()
        var at = Duration.ZERO
        superseded(fx)
        fx.link.start()
        zone.take(START.plus(at))
        var attempts = 1
        while (at < TEN_MINUTES && zone.rejected == 0 && attempts < MAX_ATTEMPTS) {
            fx.waits.awaitDelays(attempts)
            at = at.plus(fx.waits.delays[attempts - 1])
            fx.nanos.set(at.toNanos())
            superseded(fx)
            fx.waits.runNext()
            fx.waitForHellos(attempts + 1)
            zone.take(START.plus(at))
            attempts++
        }
        return zone
    }

    private companion object {
        const val CLOSE_SUPERSEDED = 4410
        const val MIN_ATTEMPTS = 10
        const val MAX_ATTEMPTS = 200
        val START: Instant = Instant.parse("2026-10-26T10:00:00Z")
        val TEN_MINUTES: Duration = Duration.ofMinutes(10)
    }
}
