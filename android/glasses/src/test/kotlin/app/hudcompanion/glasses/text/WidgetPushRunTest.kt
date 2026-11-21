// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.sgcs.G2
import app.hudcompanion.glasses.gate.FieldOne
import app.hudcompanion.glasses.gate.NativeAiFrames
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The widget push of one connect (spec widget-v1 sections 4, 5 and 8) with the real driver over a fake GATT behind
 * the adapter's gate, and a fake glasses peer that acks, nacks or stays silent ([WidgetPeer]). Bytes are the spec's
 * hex. Runs on the JVM only; nothing here was sent to real glasses.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD) // a deadlock fails the method, not the run
class WidgetPushRunTest {
    private val prelude = "08 02 10 9C 01 22 0A 1A 08 12 06 12 04 08 00 10 00"
    private val settingsTail = "22 14 12 12 08 04 10 03 1A 03 01 02 03 20 01 2A 01 04 30 00 38 01"
    private val listTail =
        "22 25 08 01 10 01 1A 1F 08 01 10 00 18 00 20 00 2A 13 57 61 79 66 69 6E 63 68 20 77 69 64 67 65 74 20 4F 4B " +
            "00 38 02"

    private fun magicHex(magic: Long?): String = "%02X".format(checkNotNull(magic))

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() {
        DeviceStore.apply("glasses", "fullyBooted", false)
        TestHooks.reset()
    }

    private fun lines(prefix: String) = TestHooks.logLines.filter { it.startsWith(prefix) }

    @Test
    fun `after both arms authenticate the first dashboard frame on the right arm is the prelude, CRC A1 42`() {
        val peer = WidgetPeer()
        peer.connect()
        assertEquals(GlassesTextState.CONNECTED, peer.glasses.state.value)
        peer.run(3_000)
        val first = peer.widgetFrames().first()
        assertEquals(0x01, first.service)
        assertEquals(prelude, first.hex)
        val packet = peer.rig.armPackets(false).first { it[6] == 0x01.toByte() }
        assertEquals("13 01 01 01 20", packet.copyOfRange(3, 8).joinToString(" ") { "%02X".format(it) })
        assertEquals("A1 42", packet.takeLast(2).joinToString(" ") { "%02X".format(it) })
    }

    @Test
    fun `on the right arm heartbeat, prelude, settings after its ack, list after its ack, then no heartbeat`() {
        val peer = WidgetPeer()
        peer.reply = { _, _ -> null }
        peer.connect()
        peer.timer.advance(1_999)
        assertEquals(0, peer.heartbeats(), "S1 waits 2 000 ms after S0")
        peer.timer.advance(1)
        assertEquals(1, peer.heartbeats(), "the heartbeat at S2")
        assertEquals(emptyList<ArmFrame>(), peer.widgetFrames())
        peer.timer.advance(199)
        assertEquals(emptyList<ArmFrame>(), peer.widgetFrames(), "the prelude waits 200 ms")
        peer.timer.advance(1)
        assertEquals(listOf(prelude), peer.widgetFrames().map { it.hex })
        peer.timer.advance(1_000)
        assertEquals(1, peer.widgetFrames().size, "no settings before the prelude's ack")
        peer.feed(0x01, WidgetWire.ack(0x01, 156, 0))
        val settings = peer.widgetFrames()[1]
        assertEquals("08 02 10 ${magicHex(settings.magic)} $settingsTail", settings.hex)
        peer.timer.advance(1_000)
        assertEquals(2, peer.widgetFrames().size, "no list before the settings' ack")
        peer.feed(0x01, WidgetWire.ack(0x01, checkNotNull(settings.magic), 0))
        val list = peer.widgetFrames()[2]
        assertEquals("08 02 10 ${magicHex(list.magic)} $listTail", list.hex)
        peer.feed(0x0C, WidgetWire.ack(0x0C, checkNotNull(list.magic), 0))
        val beats = peer.heartbeats()
        peer.timer.advance(20_000)
        assertEquals(beats, peer.heartbeats(), "a heartbeat after the list's ack")
        assertEquals(3, peer.widgetFrames().size)
        assertEquals(listOf("widget-experiment: settings=ok list=ok"), lines("widget-experiment:"))
    }

    @Test
    fun `a full connect writes only the prelude, settings and list on 0x01 and 0x0C, all on the right arm`() {
        val peer = WidgetPeer()
        val asked = CopyOnWriteArrayList<Pair<Int, Int>>()
        val gate = DriverHooks.gate
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload ->
                asked += service to FieldOne.command(payload)
                gate.allow(service, payload)
            }
        peer.connect()
        peer.run(5_000)
        assertTrue(asked.count { it == (0x01 to 2) } >= 4, "the driver's own 0x01 frames were asked too: $asked")
        assertTrue(0x0C to 2 in asked, "the driver's own 0x0C init frame was asked: $asked")
        val right = peer.widgetFrames()
        assertEquals(listOf(0x01, 0x01, 0x0C), right.map { it.service })
        assertEquals(prelude, right[0].hex)
        assertTrue(right[1].hex.endsWith(settingsTail) && right[2].hex.endsWith(listTail))
        assertEquals(emptyList<ArmFrame>(), peer.widgetFrames(left = true), "nothing on the left arm")
        val denied = TestHooks.logLines.filter { it.startsWith("DENY svc=0x01 cmd=2 bytes=30") }
        assertTrue(denied.isNotEmpty(), "the driver's init settings")
        assertTrue(TestHooks.logLines.any { it.startsWith("DENY svc=0x0C cmd=2 bytes=10") }, "the driver's 0x0C init")
    }

    @Test
    fun `a nacked settings frame still lets the list go, the summary says nack 1`() {
        val peer = WidgetPeer()
        peer.reply = { service, magic -> if (service == 0x01 && magic != 156L) 1L else 0L }
        peer.connect()
        peer.run(4_000)
        assertEquals(listOf(0x01, 0x01, 0x0C), peer.widgetFrames().map { it.service })
        assertEquals(listOf("widget-experiment: settings=nack 1 list=ok"), lines("widget-experiment:"))
        assertTrue(lines("widget_ack svc=0x01").any { "code=1" in it })
    }

    @Test
    fun `a silent peer gets each frame twice 3 000 ms apart, then timeouts, the link and the voice path go on`() {
        val peer = WidgetPeer()
        peer.reply = { _, _ -> null }
        peer.connect()
        peer.timer.advance(2_200)
        assertEquals(1, peer.widgetFrames().size)
        peer.timer.advance(2_999)
        assertEquals(1, peer.widgetFrames().size, "no resend before 3 000 ms")
        peer.timer.advance(1)
        assertEquals(listOf(prelude, prelude), peer.widgetFrames().map { it.hex }, "the same bytes once more")
        peer.timer.advance(2_999)
        assertEquals(emptyList<String>(), lines("widget_timeout"))
        peer.timer.advance(1)
        assertEquals(listOf("widget_timeout svc=0x01 magic=156 try=2"), lines("widget_timeout"), "after 6 000 ms")
        assertEquals(3, peer.widgetFrames().size, "the settings follow the prelude's timeout")
        peer.timer.advance(12_000)
        val frames = peer.widgetFrames()
        assertEquals(listOf(0x01, 0x01, 0x01, 0x01, 0x0C, 0x0C), frames.map { it.service })
        assertEquals(frames[2].hex, frames[3].hex)
        assertEquals(frames[4].hex, frames[5].hex)
        assertEquals(listOf("widget-experiment: settings=timeout list=timeout"), lines("widget-experiment:"))
        assertEquals(5, peer.heartbeats(), "heartbeats at 2, 6, 10, 14 and 18 s; the push ends at 20.2 s")
        peer.timer.advance(20_000)
        assertEquals(5, peer.heartbeats(), "the heartbeat stopped")
        assertKeepAliveAndVoiceGoOn(peer)
    }

    private fun assertKeepAliveAndVoiceGoOn(peer: WidgetPeer) {
        DeviceStore.apply("glasses", "fullyBooted", true)
        val keepAlives = peer.frames(true).count { it.service == 0x80 && it.command == 14 }
        val beat = G2::class.java.getDeclaredMethod("sendDevSettingsHeartbeat")
        beat.isAccessible = true
        beat.invoke(peer.rig.g2)
        assertEquals(keepAlives + 1, peer.frames(true).count { it.service == 0x80 && it.command == 14 }, "keep-alive")
        peer.ai(WidgetPeer.WAKE_UP)
        assertTrue(peer.glasses.nativeAi.send(NativeAiFrames.enter(9)), "ENTER after WAKE_UP")
        assertTrue(peer.frames(false).any { it.service == 0x07 && it.command == 1 }, "the ENTER frame reached the arm")
        assertEquals(GlassesTextState.CONNECTED, peer.glasses.state.value)
        assertEquals(emptyList<String>(), lines("widget-experiment: aborted"))
    }

    @Test
    fun `every inbound frame, write, ack, timeout and the end leave their log lines, the payload hex unmasked`() {
        val peer = WidgetPeer()
        peer.reply = { service, _ -> if (service == 0x0C) null else 0L }
        peer.connect()
        val long = WidgetWire.ack(0x0C, 200, 0) + Wire.lenField(9, ByteArray(30) { (it * 7).toByte() })
        peer.feed(0x0C, long)
        val hex = long.joinToString("") { "%02X".format(it) }
        assertEquals(listOf("widget_rx svc=0x0C cmd=2 len=${long.size} arm=R hex=$hex"), lines("widget_rx svc=0x0C"))
        peer.run(25_000)
        val hub = listOf("widget_tx svc=0xE0 cmd=12 arm=R hb=on", "widget_tx svc=0xE0 cmd=12 arm=R hb=off")
        assertEquals(hub, lines("widget_tx svc=0xE0"), "one line at heartbeat on and one at off")
        assertEquals(1, lines("widget_tx svc=0x01 cmd=2 len=17 arm=R magic=156 try=1").size, "the prelude")
        assertEquals(1, lines("widget_tx svc=0x01 cmd=2 len=26 arm=R").size, "the settings")
        assertEquals(2, lines("widget_ack svc=0x01").size)
        assertTrue(lines("widget_ack svc=0x01 magic=156 code=0 rtt_ms=").single().endsWith(" arm=R"))
        val list = lines("widget_tx svc=0x0C cmd=2 len=43 arm=R")
        assertEquals(listOf("try=1", "try=2"), list.map { it.substringAfterLast(' ') }, "the list and its resend")
        assertEquals(1, lines("widget_timeout svc=0x0C").size)
        assertEquals(listOf("widget-experiment: settings=ok list=timeout"), lines("widget-experiment:"))
        assertTrue(lines("widget_rx svc=0x01 cmd=2").size >= 2, "the acks of the two dashboard frames")
    }
}
