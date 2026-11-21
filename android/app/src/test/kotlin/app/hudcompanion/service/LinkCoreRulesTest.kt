// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.link.ArmFacts
import app.hudcompanion.glasses.text.link.LinkDrop
import app.hudcompanion.glasses.text.link.Stamp
import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** T1.450: the reconnect ladder with jitter, the waiting mode, the drop line and its unbounded file, the FGS type. */
class LinkCoreRulesTest {
    private var now = 0L

    @Test
    fun `the ladder is 2, 6, 10, 10 s and starts again after 30 s up`() {
        val backoff = GlassesBackoff({ now })
        val seen =
            (1..5).map {
                backoff.delayMs().also { backoff.fired() }
            }
        assertEquals(listOf(2_000L, 6_000L, 10_000L, 10_000L, 10_000L), seen)
        backoff.up()
        now += 29_999
        backoff.down()
        assertEquals(10_000L, backoff.delayMs(), "29.999 s up keeps the ladder")
        backoff.up()
        now += 30_000
        backoff.down()
        assertEquals(2_000L, backoff.delayMs(), "30 s up: back to 2 s")
    }

    @Test
    fun `every wait is within plus or minus 25 percent`() {
        for (r in listOf(0.0, 0.25, 0.5, 0.75, 1.0)) {
            val backoff = GlassesBackoff({ now }) { r }
            listOf(2_000L, 6_000L, 10_000L).forEach { base ->
                val d = backoff.delayMs()
                assertTrue(d in (base * 3 / 4)..(base * 5 / 4), "r=$r base=$base got $d")
                backoff.fired()
            }
        }
        assertEquals(1_500L, GlassesBackoff({ now }) { 0.0 }.delayMs())
        assertEquals(2_500L, GlassesBackoff({ now }) { 1.0 }.delayMs())
    }

    @Test
    fun `after 10 min without the glasses the policy waits for them, the wait stays the ladder's last step`() {
        val backoff = GlassesBackoff({ now })
        backoff.down()
        now += GlassesBackoff.WAITING_AFTER_MS - 1
        assertFalse(backoff.waiting())
        now += 1
        assertTrue(backoff.waiting())
        repeat(3) { backoff.fired() }
        assertEquals(10_000L, backoff.delayMs(), "spec B-34: no 5 min wait (R10), a failed background connect retries")
        now += 24 * 3_600_000L
        assertTrue(backoff.waiting(), "spec B-34: waiting has no time limit")
        backoff.up()
        assertFalse(backoff.waiting(), "the glasses came back")
        backoff.down()
        backoff.reset()
        now += GlassesBackoff.WAITING_AFTER_MS
        assertFalse(backoff.waiting(), "a fresh Connect starts the 10 min again")
    }

    @Test
    fun `the drop line carries every field of the drop record and no free text`() {
        val drop =
            LinkDrop(
                arm = "LEFT",
                gattStatus = 8,
                closedBy = LinkDrop.OS,
                reason = "arm-drop",
                livedMs = 90_000,
                lastSentAgoMs = 30_000,
                lastEchoAgoMs = null,
                glassesBattery = 77,
                stateBefore = "ready",
                endedBy = "radio",
                mtuLeft = 512,
                mtuRight = 247,
                priority = "balanced",
            )
        val phone =
            PhoneState(
                screenOn = false,
                idle = true,
                powerSave = false,
                serviceRunning = true,
                battery = 55,
                standbyBucket = 10,
                importance = 125,
                batteryExempt = false,
                bluetooth = "on",
            )
        val line = DropLine.format(1_731_000_000_123, drop, DropContext(3, 6_000, phone, "0.0.42-abc"))
        assertEquals(
            "t=1731000000123 arm=LEFT gatt_status=8 state_before=ready uptime_ms=90000 ended_by=radio " +
                "last_tx_l=- last_rx_l=- last_tx_r=- last_rx_r=- write_fail=- screen=no idle=yes power_save=no " +
                "standby_bucket=10 importance=125 fgs=yes battery_exempt=no bt=on attempt=3 delay_ms=6000 " +
                "battery_glasses=77 battery_phone=55 mtu_l=512 mtu_r=247 priority_l=balanced priority_r=balanced " +
                "rssi_l=- rssi_r=- fw=- app=0.0.42-abc by=os reason=arm-drop " +
                "keepalive_sent_ago_ms=30000 reply_ago_ms=-",
            line,
        )
        val keys = line.split(" ").map { it.substringBefore("=") }
        val spec =
            (
                "arm gatt_status state_before uptime_ms ended_by last_tx_l last_rx_l last_tx_r last_rx_r write_fail " +
                    "screen idle power_save standby_bucket importance fgs battery_exempt bt attempt delay_ms " +
                    "battery_glasses battery_phone mtu_l mtu_r priority_l priority_r rssi_l rssi_r fw app"
            ).split(" ")
        assertEquals(emptyList<String>(), spec - keys.toSet(), "a field of the drop record is missing")
    }

    @Test
    fun `the drop file has no size limit by default, a set bound keeps the newest lines`(
        @TempDir dir: File,
    ) {
        val open = DropRing(File(dir, "open.txt"))
        repeat(DropRing.MAX_LINES + DropRing.SLACK + 1) { open.append("t=$it") }
        assertEquals(DropRing.MAX_LINES + DropRing.SLACK + 1, open.lines().size, "spec B-77: unlimited by default")
        val ring = DropRing(File(dir, DropRing.FILE_NAME), DropRing.MAX_LINES)
        repeat(DropRing.MAX_LINES + DropRing.SLACK + 1) { ring.append("t=$it") }
        val lines = ring.lines()
        assertEquals(DropRing.MAX_LINES, lines.size)
        assertEquals("t=${DropRing.MAX_LINES + DropRing.SLACK}", lines.last())
        assertTrue(File(dir, DropRing.FILE_NAME).readLines().size <= DropRing.MAX_LINES + DropRing.SLACK)
    }

    @Test
    fun `the drop line writes per-arm stamps, write fails, RSSI and firmware when known`() {
        val arms =
            ArmFacts(
                lastTxLeft = Stamp(1_731_000_000_100, 100),
                lastRxRight = Stamp(1_731_000_000_200, 200),
                writeFail = 2,
                rssiLeft = -61,
                firmware = "L1.2.3,R1.2.4",
            )
        val drop = LinkDrop("RIGHT", 19, LinkDrop.REMOTE, "arm-drop", null, null, null, null, arms = arms)
        val phone = PhoneState(null, null, null, false, null)
        val line = DropLine.format(1, drop, DropContext(1, null, phone, null))
        val fields = line.split(" ").associate { it.substringBefore("=") to it.substringAfter("=") }
        assertEquals("1731000000100/100", fields["last_tx_l"])
        assertEquals("-", fields["last_rx_l"])
        assertEquals("-", fields["last_tx_r"])
        assertEquals("1731000000200/200", fields["last_rx_r"])
        assertEquals("2", fields["write_fail"])
        assertEquals("-61", fields["rssi_l"])
        assertEquals("-", fields["rssi_r"])
        assertEquals("L1.2.3,R1.2.4", fields["fw"])
    }

    @Test
    fun `the link service is a connectedDevice foreground service and claims no microphone`() {
        val manifest = File(androidRoot, "app/src/main/AndroidManifest.xml").readText()
        val service = manifest.substringAfter("android:name=\".service.LinkService\"").substringBefore("/>")
        assertTrue("android:foregroundServiceType=\"connectedDevice\"" in service, "the FGS type changed")
        assertFalse("microphone" in service, "the audio comes over BLE: no microphone type")
        assertFalse("FOREGROUND_SERVICE_MICROPHONE" in manifest)
        assertFalse("android.permission.RECORD_AUDIO" in manifest)
    }
}
