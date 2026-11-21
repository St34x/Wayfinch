// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.glasses.gate.WidgetEntries
import app.hudcompanion.glasses.gate.WidgetEntry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/**
 * The widget run fed by the phone's to-do list (row A of the widget diagnosis of 2026-11-20): the app replaces the
 * whole entry list on every change of the open items, and each real change starts a run within the operator's
 * 5-10 s window (`windowMs`, the lower end), with the real driver over a fake GATT behind the adapter's gate and the
 * fake glasses peer ([WidgetPeer]). JVM only; nothing here was sent to real glasses.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD) // a deadlock fails the method, not the run
class WidgetTodoFeedRunTest {
    private val milk = WidgetEntry(3, "Buy milk")
    private val call = WidgetEntry(7, "Call Anna")
    private val plants = WidgetEntry(9, "Water plants")

    private val windowMs = 5_000L // the lower end of the operator's 5-10 s window (decision 2026-11-20 11:22)

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() {
        DeviceStore.apply("glasses", "fullyBooted", false)
        TestHooks.reset()
    }

    private fun hex(text: String): String = text.toByteArray().joinToString(" ") { "%02X".format(it) }

    /** A connected peer that ran its first push with an empty list (prelude and settings, no list). */
    private fun connected(): WidgetPeer {
        val peer = WidgetPeer(entries = WidgetEntries(emptyList()))
        peer.connect()
        peer.run(10_000)
        assertEquals(listOf(0x01, 0x01), peer.widgetFrames().map { it.service }, "the empty first push")
        return peer
    }

    /** Replaces the list with [next] and moves the timer by the window; returns the frames sent in it. */
    private fun change(
        peer: WidgetPeer,
        next: List<WidgetEntry>,
    ): List<ArmFrame> {
        val before = peer.widgetFrames().size
        peer.entries.replace(next)
        peer.run(windowMs)
        return peer.widgetFrames().drop(before)
    }

    @Test
    fun `a new list from the phone starts a run within the window and the list frame carries its entries in order`() {
        val peer = connected()
        val sent = change(peer, listOf(milk, call))
        assertEquals(listOf(0x01, 0x01, 0x0C), sent.map { it.service }, "prelude, settings with Reminders, list")
        val list = sent[2].hex
        assertTrue(list.contains(hex("Buy milk")) && list.contains(hex("Call Anna")), list)
        assertTrue(list.indexOf(hex("Buy milk")) < list.indexOf(hex("Call Anna")), "the phone's order")
        assertEquals(listOf(milk, call), peer.entries.all())
    }

    @Test
    fun `a tick, a delete and an add on the phone each start a run within the window`() {
        val peer = connected()
        assertEquals(3, change(peer, listOf(milk, call)).size, "two open items")
        val ticked = change(peer, listOf(call))
        assertEquals(listOf(0x01, 0x01, 0x0C), ticked.map { it.service }, "Buy milk ticked on the phone")
        assertFalse(ticked[2].hex.contains(hex("Buy milk")))
        val deleted = change(peer, emptyList())
        assertEquals(listOf(0x01, 0x01), deleted.map { it.service }, "the last item deleted: no list frame")
        val added = change(peer, listOf(plants))
        assertEquals(listOf(0x01, 0x01, 0x0C), added.map { it.service }, "an item added by voice or on the phone")
        assertTrue(added[2].hex.contains(hex("Water plants")))
    }

    @Test
    fun `the same open items again start no run`() {
        val peer = connected()
        change(peer, listOf(milk))
        val lines = TestHooks.logLines.size
        assertEquals(emptyList<ArmFrame>(), change(peer, listOf(milk)), "nothing changed")
        assertEquals(lines, TestHooks.logLines.size, "not even a held-change line")
    }

    @Test
    fun `an emptied list sends no list frame and holds no debug entry, and no title reaches the log`() {
        val peer = connected()
        change(peer, listOf(milk, call))
        change(peer, emptyList())
        assertEquals(emptyList<WidgetEntry>(), peer.entries.all())
        assertFalse(peer.entries.all().any { it.uid == WidgetEntries.TEST.uid })
        assertFalse(TestHooks.logLines.any { "Buy milk" in it || "Call Anna" in it }, "titles in the log")
    }
}
