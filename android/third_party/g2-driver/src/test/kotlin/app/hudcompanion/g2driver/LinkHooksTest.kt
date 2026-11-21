// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** T1.450: the link seam's decisions and events, and the periods the vendored driver uses through it. */
class LinkHooksTest {
    private class Seen : DriverHooks.Listener {
        override val context get() = throw UnsupportedOperationException()
        val events = mutableListOf<String>()

        override fun keepAliveSent(left: Boolean) {
            events += "sent $left"
        }

        override fun keepAliveEcho(side: String) {
            events += "echo $side"
        }

        override fun linkAuthenticated() {
            events += "auth"
        }

        override fun authRefused(side: String) {
            events += "refused $side"
        }

        override fun armDropped(
            side: String,
            status: Int,
        ) {
            events += "drop $side $status"
        }
    }

    @Test
    fun `page heartbeat only while our page is up, a skip is counted`() {
        val before = LinkHooks.skippedBeats
        assertFalse(LinkHooks.pageBeat(booted = true, pageUp = false))
        assertEquals(before, LinkHooks.skippedBeats, "no page: no heartbeat and no skip")
        assertTrue(LinkHooks.pageBeat(booted = true, pageUp = true))
        assertFalse(LinkHooks.pageBeat(booted = false, pageUp = true))
        assertEquals(before + 1, LinkHooks.skippedBeats)
    }

    @Test
    fun `the window beat goes out only with no page, a booted link and the Even AI window open`() {
        val old = LinkHooks.aiWindow
        try {
            LinkHooks.aiWindow = false
            assertFalse(LinkHooks.windowBeat(booted = true, pageUp = false), "no window: no beat without a page")
            LinkHooks.aiWindow = true
            assertTrue(LinkHooks.windowBeat(booted = true, pageUp = false))
            assertFalse(LinkHooks.windowBeat(booted = false, pageUp = false), "link not booted")
            assertFalse(LinkHooks.windowBeat(booted = true, pageUp = true), "a page has its own beat")
        } finally {
            LinkHooks.aiWindow = old
        }
        val g2 = File("src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readText()
        val beat = g2.substringAfter("private fun sendEvenHubHeartbeat()").substringBefore("val msg =")
        val send =
            "if (app.hudcompanion.g2driver.LinkHooks.windowBeat(isFullyBooted, pageCreated)) sendEvenHubCommand(" +
                "EvenHubProto.evenHubMessage(EvenHubCmd.HEARTBEAT, 14, byteArrayOf(0x08, 0x00), " +
                "sendManager.nextMagicRandom())); return"
        assertTrue(send in beat, beat)
    }

    @Test
    fun `no page heartbeat is built while the app holds every page frame on the phone`() {
        val old = LinkHooks.pageHeld
        try {
            LinkHooks.pageHeld = true
            assertFalse(LinkHooks.pageBeat(booted = true, pageUp = true), "the screen is the firmware's: no beat")
            LinkHooks.pageHeld = false
            assertTrue(LinkHooks.pageBeat(booted = true, pageUp = true), "our page is up and taken: the beat goes")
        } finally {
            LinkHooks.pageHeld = old
        }
    }

    @Test
    fun `the keep-alive post goes to the app's wake timer, a repost replaces it and a cancel ends it`() {
        val old = LinkHooks.wake
        val armed = mutableListOf<Long>()
        var cancelled = 0
        try {
            LinkHooks.wake = { delayMs, _ ->
                armed += delayMs
                val cancel: () -> Unit = { cancelled++ }
                cancel
            }
            val work = Runnable {}
            LinkHooks.post(work, LinkHooks.KEEPALIVE_MS)
            assertEquals(listOf(LinkHooks.KEEPALIVE_MS), armed)
            LinkHooks.post(work, LinkHooks.KEEPALIVE_MS)
            assertEquals(1, cancelled, "one pending keep-alive per runnable: the repost cancels the earlier one")
            LinkHooks.cancel(work)
            assertEquals(2, cancelled, "stopHeartbeats cancels the wake timer too")
            LinkHooks.cancel(work)
            assertEquals(2, cancelled, "nothing left to cancel")
        } finally {
            LinkHooks.wake = old
        }
    }

    @Test
    fun `one battery read every 5th keep-alive (5 min)`() {
        val due = (1..LinkHooks.BATTERY_EVERY * 2).count { LinkHooks.batteryDue() }
        assertEquals(2, due)
    }

    @Test
    fun `events reach the listener and a throwing listener does not stop the driver`() {
        val seen = Seen()
        val old = DriverHooks.listener
        try {
            DriverHooks.listener = seen
            assertTrue(LinkHooks.keepAlive(booted = true, left = true))
            assertFalse(LinkHooks.keepAlive(booted = false, left = false))
            LinkHooks.echo("R")
            LinkHooks.authenticated()
            LinkHooks.authRefused("L")
            LinkHooks.armDropped("LEFT", 8)
            assertEquals(listOf("sent true", "echo R", "auth", "refused L", "drop LEFT 8"), seen.events)
            DriverHooks.listener =
                object : DriverHooks.Listener {
                    override val context get() = throw UnsupportedOperationException()

                    override fun linkAuthenticated(): Unit = error("planted")
                }
            LinkHooks.authenticated() // logged and dropped
        } finally {
            DriverHooks.listener = old
        }
    }

    @Test
    fun `the driver posts its heartbeats on the seam with 4 s and 60 s, never on the main looper`() {
        assertEquals(4_000L, LinkHooks.PAGE_HEARTBEAT_MS)
        assertEquals(60_000L, LinkHooks.KEEPALIVE_MS)
        assertEquals(2_000L, LinkHooks.KEEPALIVE_RIGHT_LAG_MS)
        val g2 = File("src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readText()
        val beats = g2.substringAfter("private fun startHeartbeats()").substringBefore("// Display reconcile loop")
        assertFalse("mainHandler.postDelayed" in beats, "a heartbeat timer is back on the main looper")
        assertEquals(4, Regex("""LinkHooks\.post\(""").findAll(beats).count())
        assertTrue("left = true, right = false); app.hudcompanion.g2driver.LinkHooks.later" in g2, "left then right")
        assertTrue("if (side == \"LEFT\") leftGatt?.close()" in g2, "one arm's drop closes only that arm")
        assertTrue("leftGatt = leftGatt ?: app.hudcompanion.g2driver.GattConnect" in g2, "a retry keeps the live arm")
        assertEquals(2, Regex("""gattOpQueue\.clear\(\); gattOpInProgress = false""").findAll(g2).count())
    }

    @Test
    fun `each arm asks priority HIGH, then MTU 512, logs every CCCD write and answer, no automatic MTU`() {
        assertEquals(512, LinkHooks.MTU_REQUEST)
        val g2 = File("src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readText()
        val connected = g2.substringAfter("G2: Connected to \$side").substringBefore("STATE_DISCONNECTED")
        val ask = "LinkHooks.highFirst(gatt).requestMtu(app.hudcompanion.g2driver.LinkHooks.MTU_REQUEST)"
        val mtu = connected.indexOf(ask)
        assertTrue(mtu >= 0, "priority HIGH is not asked before the 512 MTU request")
        assertFalse("requestMtu(247)" in g2, "the old 247 request is back")
        assertTrue("gattOpInProgress = true; Bridge.log(\"G2: cccd-write next\")" in g2, "a CCCD write is not logged")
        assertTrue("gattOpInProgress = false; Bridge.log(\"G2: cccd-done \$side " in g2, "a CCCD answer is not logged")
        val connect = File("src/main/kotlin/app/hudcompanion/g2driver/GattConnect.kt").readText()
        assertFalse("setAutomaticMtuEnabled(" in connect, "the stack would negotiate its own MTU")
    }

    @Test
    fun `the right arm is dialled before the left one, both overloads ask LE transport`() {
        val g2 = File("src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readText()
        val dial = g2.substringAfter("fun connectByAddress(").substringBefore("return true")
        val right = dial.indexOf("rightGatt = rightGatt ?: app.hudcompanion.g2driver.GattConnect.connect(")
        val left = dial.indexOf("leftGatt = leftGatt ?: app.hudcompanion.g2driver.GattConnect.connect(")
        assertTrue(right in 0 until left, "the right arm is not dialled first")
        val connect = File("src/main/kotlin/app/hudcompanion/g2driver/GattConnect.kt").readText()
        assertTrue("connectGatt(context, auto, callback, BluetoothDevice.TRANSPORT_LE)" in connect, "LEGACY not LE")
    }

    @Test
    fun `frames, RSSI and the info reply reach the listener, a failed RSSI read does not`() {
        val seen = mutableListOf<String>()
        val old = DriverHooks.listener
        try {
            DriverHooks.listener =
                object : DriverHooks.Listener {
                    override val context get() = throw UnsupportedOperationException()

                    override fun frameOut(
                        side: String,
                        status: Int,
                    ) {
                        seen += "out $side $status"
                    }

                    override fun frameIn(side: String) {
                        seen += "in $side"
                    }

                    override fun rssi(
                        side: String,
                        value: Int,
                    ) {
                        seen += "rssi $side $value"
                    }

                    override fun deviceInfo() {
                        seen += "info"
                    }
                }
            LinkHooks.wrote("LEFT", 0)
            LinkHooks.heard("RIGHT")
            LinkHooks.rssi("LEFT", -61, 0)
            LinkHooks.rssi("RIGHT", -70, 133)
            LinkHooks.infoReply()
            assertEquals(listOf("out LEFT 0", "in RIGHT", "rssi LEFT -61", "info"), seen)
        } finally {
            DriverHooks.listener = old
        }
        val g2 = File("src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readText()
        assertTrue("return; app.hudcompanion.g2driver.LinkHooks.heard(side)" in g2, "notifications are not stamped")
        assertTrue("LinkHooks.wrote(side, status)" in g2, "writes are not stamped")
        assertTrue("LinkHooks.rssi(side, rssi, status)" in g2, "RSSI answers are not told")
        assertTrue("setFullyConnected(); app.hudcompanion.g2driver.LinkHooks.infoReply()" in g2, "no info reply")
        assertFalse("// Bridge.log(\"G2: Left firmware" in g2, "firmware versions are not logged")
    }
}
