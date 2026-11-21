// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.core.settings.WidgetEmptyMode
import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.glasses.gate.WidgetChoice
import app.hudcompanion.glasses.gate.WidgetEntries
import app.hudcompanion.glasses.gate.WidgetEntry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/**
 * The empty state of the widget run (operator order 2026-11-16 and his correction of the same day) with the real
 * driver over a fake GATT behind the adapter's gate and the fake glasses peer ([WidgetPeer]): an empty entry list
 * takes only Reminders (4) out of the widget order (count 0 when nothing is left), a tick report removes the entry
 * and runs the push again, a re-added entry brings Reminders back. Bytes are hex written out here. JVM only; nothing
 * here was sent to real glasses.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD) // a deadlock fails the method, not the run
class WidgetEmptyStateRunTest {
    private val settingsTail = "22 14 12 12 08 04 10 03 1A 03 01 02 03 20 01 2A 01 04 30 00 38 01"
    private val noneTail = "22 11 12 0F 08 04 10 03 1A 03 01 02 03 20 00 30 00 38 01"
    private val tickOfOne = "08 01 10 07 1A 04 08 01 18 01"

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() {
        DeviceStore.apply("glasses", "fullyBooted", false)
        TestHooks.reset()
    }

    private fun lines(prefix: String) = TestHooks.logLines.filter { it.startsWith(prefix) }

    private fun bytes(text: String): ByteArray = text.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    private fun head(frame: ArmFrame): String = "08 02 10 %02X".format(checkNotNull(frame.magic))

    @Test
    fun `an empty list in hide mode sends the count-0 settings frame, no list, and logs its ack code`() {
        val peer = WidgetPeer(entries = WidgetEntries(emptyList()))
        peer.connect()
        peer.run(10_000)
        val right = peer.widgetFrames()
        assertEquals(listOf(0x01, 0x01), right.map { it.service }, "prelude and settings, no 0x0C list")
        assertEquals("${head(right[1])} $noneTail", right[1].hex)
        assertEquals(23, right[1].payload.size)
        assertEquals(listOf("widget: settings count=0 ack=0"), lines("widget: settings"))
        assertEquals(listOf("widget-experiment: settings=ok list=none"), lines("widget-experiment:"))
    }

    @Test
    fun `a tick of the test entry removes it, logs the uid only, and the next push hides Reminders`() {
        val peer = WidgetPeer()
        peer.connect()
        peer.run(10_000)
        assertEquals(listOf(0x01, 0x01, 0x0C), peer.widgetFrames().map { it.service })
        peer.feed(0x0C, bytes(tickOfOne))
        assertEquals(listOf("widget: tick uid=1"), lines("widget: tick"))
        assertEquals(emptyList<WidgetEntry>(), peer.entries.all())
        peer.run(10_000)
        val after = peer.widgetFrames().drop(3)
        assertEquals(listOf(0x01, 0x01), after.map { it.service }, "prelude and settings again, no list")
        assertEquals("${head(after[1])} $noneTail", after[1].hex)
        assertEquals(listOf("widget: settings count=0 ack=0"), lines("widget: settings"))
    }

    @Test
    fun `re-adding the test entry after the hide brings Reminders and the list back`() {
        val peer = WidgetPeer(entries = WidgetEntries(emptyList()))
        peer.connect()
        peer.run(10_000)
        assertEquals(2, peer.widgetFrames().size)
        assertTrue(peer.entries.add(WidgetEntries.TEST))
        peer.run(10_000)
        val after = peer.widgetFrames().drop(2)
        assertEquals(listOf(0x01, 0x01, 0x0C), after.map { it.service })
        assertEquals("${head(after[1])} $settingsTail", after[1].hex)
        assertTrue(after[2].hex.contains("57 61 79 66 69 6E 63 68 20 77 69 64 67 65 74 20 4F 4B 00 38 02"))
    }

    @Test
    fun `with another widget in the order only Reminders leaves it when the list empties, the other stays`() {
        val entries = WidgetEntries()
        entries.order = listOf(3, 4)
        val peer = WidgetPeer(entries = entries)
        peer.connect()
        peer.run(10_000)
        val first = peer.widgetFrames()
        assertTrue(first[1].hex.endsWith("20 02 2A 02 03 04 30 00 38 01"), "order [3,4] with the list: ${first[1].hex}")
        peer.feed(0x0C, bytes(tickOfOne))
        peer.run(10_000)
        val after = peer.widgetFrames().drop(3)
        assertEquals(listOf(0x01, 0x01), after.map { it.service })
        val calendar = "22 14 12 12 08 04 10 03 1A 03 01 02 03 20 01 2A 01 03 30 00 38 01"
        assertEquals("${head(after[1])} $calendar", after[1].hex)
        assertEquals(listOf("widget: settings count=1 ack=0"), lines("widget: settings"))
        assertEquals(listOf(3, 4), entries.order, "the order we send with entries stays remembered")
    }

    @Test
    fun `no_tasks mode sends one No tasks entry while empty and sends it again when it is ticked`() {
        val choice = WidgetChoice(on = true, twelveHour = false, metric = true, emptyMode = WidgetEmptyMode.NO_TASKS)
        val peer = WidgetPeer(WidgetEntries(emptyList())) { choice }
        peer.connect()
        peer.run(10_000)
        val right = peer.widgetFrames()
        assertEquals(listOf(0x01, 0x01, 0x0C), right.map { it.service })
        assertEquals("${head(right[1])} $settingsTail", right[1].hex)
        val noTasks = "08 FF FF FF FF 07 10 00 18 00 20 00 2A 09 4E 6F 20 74 61 73 6B 73 00 38 02"
        assertEquals("${head(right[2])} 22 1F 08 01 10 01 1A 19 $noTasks", right[2].hex)
        peer.feed(0x0C, bytes("08 01 10 07 1A 08 08 FF FF FF FF 07 18 01"))
        assertEquals(listOf("widget: tick uid=2147483647"), lines("widget: tick"))
        peer.run(10_000)
        assertEquals(listOf(0x01, 0x01, 0x0C), peer.widgetFrames().drop(3).map { it.service }, "sent again")
    }

    @Test
    fun `a refused count-0 frame logs the glasses' code, a silent one logs timeout`() {
        val nack = WidgetPeer(entries = WidgetEntries(emptyList()))
        nack.reply = { service, magic -> if (service == 0x01 && magic != 156L) 1L else 0L }
        nack.connect()
        nack.run(10_000)
        assertEquals(listOf("widget: settings count=0 ack=1"), lines("widget: settings"))
        TestHooks.reset()
        val silent = WidgetPeer(entries = WidgetEntries(emptyList()))
        silent.reply = { _, magic -> if (magic == 156L) 0L else null }
        silent.connect()
        silent.run(20_000)
        assertEquals(listOf("widget: settings count=0 ack=timeout"), lines("widget: settings"))
    }
}
