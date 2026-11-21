// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.WidgetHooks
import app.hudcompanion.glasses.gate.WidgetChoice
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/**
 * What stops, holds back and repeats the widget push (spec widget-v1 section 4): a reconnect and an app restart, our
 * screen and the Even AI window at S1, a WAKE_UP in the middle, the key OFF, and the answer to an inbound command 3.
 * The real driver over a fake GATT, the JVM only.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD) // a deadlock fails the method, not the run
class WidgetPushEventsTest {
    private val ack4 = "08 04 10 2C 2A 04 08 01 10 00"

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun lines(prefix: String) = TestHooks.logLines.filter { it.startsWith(prefix) }

    private fun magics(frames: List<ArmFrame>) = frames.filter { it.magic != 156L }.map { it.magic }

    @Test
    fun `an arm drop and a re-auth run the whole push again with new magics, and so does a new driver`() {
        val peer = WidgetPeer()
        peer.connect()
        peer.run(4_000)
        val first = peer.widgetFrames()
        assertEquals(3, first.size)
        checkNotNull(DriverHooks.listener).log("G2: Disconnected LEFT")
        assertEquals(GlassesTextState.DISCONNECTED, peer.glasses.state.value)
        peer.glasses.connect()
        assertEquals(GlassesTextState.CONNECTED, peer.glasses.state.value)
        peer.run(4_000)
        val again = peer.widgetFrames().drop(3)
        assertEquals(listOf(0x01, 0x01, 0x0C), again.map { it.service })
        assertEquals(first[0].hex, again[0].hex, "the prelude again")
        assertTrue(magics(first).none { it in magics(again) }, "new magics: ${magics(first)} then ${magics(again)}")
        assertEquals(2, lines("widget-experiment: settings=ok list=ok").size)

        val restarted = WidgetPeer() // the app's restart: a new adapter and a new driver instance
        assertEquals(GlassesTextState.RELEASED, peer.glasses.state.value)
        restarted.connect()
        restarted.run(4_000)
        val third = restarted.widgetFrames()
        assertEquals(listOf(0x01, 0x01, 0x0C), third.map { it.service })
        assertNotEquals(third[1].magic, third[2].magic)
        assertTrue(WidgetHooks.seam(restarted.rig.g2) !== WidgetHooks.seam(peer.rig.g2), "one seam per driver")
    }

    @Test
    fun `with our screen taken at S1 nothing is sent until the release, then the push runs 2 000 ms later`() {
        val peer = WidgetPeer()
        peer.connect()
        peer.glasses.screen.take()
        peer.run(20_000)
        assertEquals(0, peer.heartbeats())
        assertEquals(emptyList<ArmFrame>(), peer.widgetFrames())
        peer.glasses.screen.release()
        peer.run(1_950)
        assertEquals(0, peer.heartbeats(), "2 000 ms after the release")
        peer.run(2_000)
        assertEquals(listOf(0x01, 0x01, 0x0C), peer.widgetFrames().map { it.service })
    }

    @Test
    fun `with an Even AI turn open at S1 nothing is sent until EXIT`() {
        val peer = WidgetPeer()
        peer.connect()
        peer.ai(WidgetPeer.WAKE_UP)
        peer.run(20_000)
        assertEquals(0, peer.heartbeats())
        assertEquals(emptyList<ArmFrame>(), peer.widgetFrames())
        peer.ai(WidgetPeer.EXIT)
        peer.run(4_000)
        assertEquals(listOf(0x01, 0x01, 0x0C), peer.widgetFrames().map { it.service })
    }

    @Test
    fun `a WAKE_UP while the settings wait for their ack aborts the push, after EXIT it restarts from S1`() {
        val peer = WidgetPeer()
        peer.reply = { service, magic -> if (service == 0x01 && magic == 156L) 0L else null }
        peer.connect()
        peer.run(2_500)
        assertEquals(2, peer.widgetFrames().size, "the prelude and the settings (S4)")
        peer.ai(WidgetPeer.WAKE_UP)
        assertEquals(listOf("widget-experiment: aborted reason=ai_window"), lines("widget-experiment:"))
        val beats = peer.heartbeats()
        peer.run(30_000)
        assertEquals(2, peer.widgetFrames().size, "no 0x01 / 0x0C frame after the WAKE_UP")
        assertEquals(beats, peer.heartbeats(), "no 0xE0:12 after the WAKE_UP")
        assertTrue(lines("widget_tx svc=0xE0 cmd=12 arm=R hb=off").isNotEmpty())
        peer.reply = { _, _ -> 0L }
        peer.ai(WidgetPeer.EXIT)
        peer.run(4_000)
        val after = peer.widgetFrames().drop(2)
        assertEquals(listOf(0x01, 0x01, 0x0C), after.map { it.service }, "the push again from S1")
        assertEquals("widget-experiment: settings=ok list=ok", lines("widget-experiment:").last())
    }

    @Test
    fun `with the key off nothing of the push is sent, a command 3 is logged and not answered`() {
        val peer = WidgetPeer { WidgetChoice(on = false, twelveHour = false, metric = true) }
        peer.connect()
        peer.run(25_000)
        peer.respond(left = false)
        peer.respond(left = true)
        assertEquals(emptyList<ArmFrame>(), peer.widgetFrames())
        assertEquals(emptyList<ArmFrame>(), peer.widgetFrames(left = true))
        assertEquals(0, peer.heartbeats())
        assertEquals(listOf("widget-experiment: off"), lines("widget-experiment:"))
        assertEquals(2, lines("widget_rx svc=0x01 cmd=3 len=").size)
    }

    @Test
    fun `a command 3 from the left arm gets one answer on the left arm and none from the driver`() {
        val peer = WidgetPeer()
        peer.connect()
        peer.respond(left = true, magic = 0x2C, packageId = 1)
        val left = peer.widgetFrames(left = true)
        assertEquals(listOf(ack4), left.map { it.hex })
        assertEquals(emptyList<ArmFrame>(), peer.widgetFrames().filter { it.command == 4 }, "no cmd 4 on the right")
        assertEquals(listOf("widget_tx svc=0x01 cmd=4 len=10 arm=L magic=44 try=1"), lines("widget_tx svc=0x01 cmd=4"))
    }
}
