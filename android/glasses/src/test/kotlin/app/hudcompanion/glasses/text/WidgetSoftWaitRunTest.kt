// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.glasses.gate.DashWeather
import app.hudcompanion.glasses.gate.DashboardWeather
import app.hudcompanion.glasses.gate.WidgetEntry
import app.hudcompanion.glasses.gate.WidgetFrames
import app.hudcompanion.glasses.text.link.LinkStep
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/**
 * The widget run on a link made through the 6 s auth soft wait (the operator's APK 5901 log: connect 2 went on with
 * `auth unacked`, and the weather update and the tick of the last entry after it sent no `widget_tx`). The real driver
 * over a fake GATT whose arms never answer auth ([WidgetPeer] with `answersAuth = false`): the soft wait passes on the
 * hand-moved timer and the run starts as after both arms' answers. JVM only; nothing here was sent to real glasses.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD) // a deadlock fails the method, not the run
class WidgetSoftWaitRunTest {
    private val at = 1_790_000_000_000L
    private val tickOfOne = "08 01 10 07 1A 04 08 01 18 01"
    private val noneTail = "22 11 12 0F 08 04 10 03 1A 03 01 02 03 20 00 30 00 38 01"

    @BeforeEach
    fun clean() {
        TestHooks.reset()
        DashboardWeather.publish(null)
    }

    @AfterEach
    fun restore() {
        DashboardWeather.publish(null)
        DeviceStore.apply("glasses", "fullyBooted", false)
        TestHooks.reset()
    }

    private fun lines(prefix: String) = TestHooks.logLines.filter { it.startsWith(prefix) }

    private fun bytes(text: String): ByteArray = text.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    /** Connects with no auth answer and moves the hand timer past the soft wait and the whole first run. */
    private fun softWaitLink(peer: WidgetPeer) {
        peer.connect()
        assertEquals(GlassesTextState.CONNECTING, peer.glasses.state.value, "no auth answer of either arm")
        peer.run(LinkStep.AUTH.limitMs + RUN_MS)
        assertTrue(AdapterLines.AUTH_UNACKED in TestHooks.logLines, "the link went on through the soft wait")
        assertEquals(GlassesTextState.CONNECTED, peer.glasses.state.value)
        assertEquals(null, peer.glasses.hint.value, "auth_unacked shows no hint")
    }

    @Test
    fun `auth unacked starts the run, and a weather value published after it goes out as one weather widget_tx`() {
        val peer = WidgetPeer(answersAuth = false)
        peer.connect()
        DashboardWeather.publish(DashWeather(21, 1, at))
        assertEquals(listOf("widget: weather change, no push now phase=idle"), lines("widget: weather change"))
        peer.run(LinkStep.AUTH.limitMs + RUN_MS)
        assertTrue(AdapterLines.AUTH_UNACKED in TestHooks.logLines)
        assertEquals(listOf(0x01, 0x01, 0x01, 0x0C), peer.widgetFrames().map { it.service }, "with the value of S2")
        assertEquals(listOf("widget-experiment: settings=ok list=ok weather=ok"), lines("widget-experiment:"))
        val rain = DashWeather(-3, 5, at)
        DashboardWeather.publish(rain)
        peer.run(RUN_MS)
        val frames = peer.widgetFrames()
        assertEquals(5, frames.size, "one frame more: the new weather")
        val weather = frames.last()
        assertEquals(0x01, weather.service)
        val magic = checkNotNull(weather.magic)
        assertArrayEquals(WidgetFrames.weather(magic, rain, WidgetFrames.CELSIUS), weather.payload)
        assertEquals(1, lines("widget_tx svc=0x01").count { it.contains("magic=$magic try=1") }, "its widget_tx line")
        assertEquals("widget-experiment: weather=ok", lines("widget-experiment:").last())
    }

    @Test
    fun `auth unacked starts the run, and a tick of the last entry sends the settings without Reminders`() {
        val peer = WidgetPeer(answersAuth = false)
        softWaitLink(peer)
        assertEquals(listOf(0x01, 0x01, 0x0C), peer.widgetFrames().map { it.service }, "prelude, settings, list")
        peer.feed(0x0C, bytes(tickOfOne))
        assertEquals(listOf("widget: tick uid=1"), lines("widget: tick"))
        assertEquals(emptyList<WidgetEntry>(), peer.entries.all())
        peer.run(RUN_MS)
        val after = peer.widgetFrames().drop(3)
        assertEquals(listOf(0x01, 0x01), after.map { it.service }, "prelude and settings again, no list")
        assertEquals("08 02 10 %02X $noneTail".format(checkNotNull(after[1].magic)), after[1].hex)
        assertEquals(listOf("widget: settings count=0 ack=0"), lines("widget: settings"))
        assertEquals(emptyList<String>(), lines("widget: list change"), "the run was not idle: nothing held")
    }

    @Test
    fun `a late auth answer after the soft wait arms one more run, with no frame sent twice`() {
        val peer = WidgetPeer(answersAuth = false)
        softWaitLink(peer)
        assertEquals(listOf(0x01, 0x01, 0x0C), peer.widgetFrames().map { it.service })
        peer.rig.answerAuth()
        assertEquals(null, peer.glasses.hint.value, "the real answer came")
        peer.run(RUN_MS)
        assertEquals(listOf(0x01, 0x01, 0x0C, 0x01, 0x01, 0x0C), peer.widgetFrames().map { it.service })
        assertEquals(2, lines("widget-experiment: settings=ok list=ok").size, "the soft-wait run and one more")
        assertEquals(1, peer.glasses.linkNumber.get(), "the late answer is the same link")
        assertEquals(emptyList<String>(), TestHooks.logLines.filter { it.contains("try=2") }, "no resend")
    }

    @Test
    fun `a late auth answer while the soft-wait run is in flight aborts it once and its frame is never resent`() {
        val peer = WidgetPeer(answersAuth = false)
        peer.connect()
        var waited = 0L
        while (peer.widgetFrames().isEmpty() && waited < LinkStep.AUTH.limitMs + RUN_MS) {
            peer.run(WidgetPeer.STEP_MS)
            waited += WidgetPeer.STEP_MS
        }
        val before = peer.widgetFrames().size
        assertTrue(before in 1..2, "the run is in flight: $before frame(s)")
        peer.rig.answerAuth()
        assertEquals(listOf("widget-experiment: aborted reason=link"), lines("widget-experiment: aborted"))
        peer.run(RUN_MS)
        assertEquals(listOf(0x01, 0x01, 0x0C), peer.widgetFrames().drop(before).map { it.service }, "one new run")
        assertEquals(listOf("widget-experiment: settings=ok list=ok"), lines("widget-experiment: settings"))
        assertEquals(emptyList<String>(), TestHooks.logLines.filter { it.contains("try=2") }, "no resend")
        assertEquals(emptyList<String>(), lines("widget_timeout"))
    }

    @Test
    fun `a weather or list change before the first run logs the phase and sends nothing`() {
        val peer = WidgetPeer()
        DashboardWeather.publish(DashWeather(21, 1, at))
        assertTrue(peer.entries.done(1))
        assertEquals(
            listOf("widget: weather change, no push now phase=idle", "widget: list change, no push now phase=idle"),
            lines("widget: "),
        )
        assertEquals(emptyList<ArmFrame>(), peer.widgetFrames())
    }

    private companion object {
        /** More than the 2 s settle plus a whole run with every ack at once (four frames). */
        private const val RUN_MS = 10_000L
    }
}
