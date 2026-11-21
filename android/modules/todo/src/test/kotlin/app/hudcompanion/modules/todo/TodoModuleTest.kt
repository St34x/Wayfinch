// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import app.hudcompanion.moduleapi.fake.FakeModuleHost
import app.hudcompanion.moduleapi.glance.GlanceValue
import app.hudcompanion.moduleapi.glance.GlyphId
import app.hudcompanion.moduleapi.widget.WidgetRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDateTime

/** The module on a fake host: card rows, glances (SAT-DT-264-07) and the title canary (SAT-DT-264-01). */
class TodoModuleTest {
    @TempDir
    lateinit var dir: File

    private val now = LocalDateTime.of(2026, 11, 11, 12, 0)
    private var alarmAt: LocalDateTime? = LocalDateTime.of(2026, 11, 12, 7, 0)

    private fun module(book: TodoBook) = TodoModule(book, { alarmAt }) { now }

    @Test
    fun `card rows - alarm first, open items with due lines, done items hidden`() {
        val book = StoreRig(dir).book()
        book.add("Buy milk", LocalDateTime.of(2026, 11, 12, 9, 30))
        book.add("Call the bank")
        book.add("Done one")
        book.edit { it.tick(3) }
        val rows = listOf("Alarm 07:00", "$MARKER Buy milk", "  Tmr, 09:30", "$MARKER Call the bank")
        val widget = requireNotNull(module(book).widget)
        assertEquals(rows, widget.card(8).rows)
        assertEquals(rows, widget.full().rows)
        alarmAt = null
        assertEquals(rows.drop(1), widget.card(8).rows)
    }

    @Test
    fun `due lines follow the card table`() {
        val at = { d: Int, h: Int -> LocalDateTime.of(2026, 11, d, h, 0) }
        assertEquals("Today, 18:00", dueLine(at(11, 18), now))
        assertEquals("Tmr, 09:00", dueLine(at(12, 9), now))
        assertEquals("Fri, 10:00", dueLine(at(13, 10), now))
        assertEquals("Nov 30, 08:00", dueLine(at(30, 8), now))
        assertEquals("! Mon, 09:00", dueLine(at(9, 9), now))
        assertEquals("! Today, 11:00", dueLine(at(11, 11), now))
    }

    @Test
    fun `the widget is registered for dashboard cards through the widget surface`() {
        val module = module(StoreRig(dir).book())
        val registry = WidgetRegistry {}
        registry.register(module.manifest, requireNotNull(module.widget))
        val focused = registry.focused(listOf("todo")) { true }
        assertEquals("todo", focused?.moduleId)
        assertSame(module.widget, focused?.widget)
    }

    @Test
    fun `SAT-DT-264-07 glances carry the alarm time and the open count, follow every change, never a title`() {
        val book = StoreRig(dir).book()
        val module = module(book)
        val host = FakeModuleHost(module.manifest)
        module.start(host.context)
        assertEquals(GlanceValue(GlyphId.LIST, "0"), host.glances.values[KIND_OPEN])
        book.add("Buy milk")
        book.add("Call the bank")
        assertEquals(GlanceValue(GlyphId.ALARM, "07:00"), host.glances.values[KIND_ALARM])
        assertEquals(GlanceValue(GlyphId.LIST, "2"), host.glances.values[KIND_OPEN])
        host.glances.values.values
            .forEach { assertTrue(it == null || it.textAllowed(), it.toString()) }
        alarmAt = null
        module.refresh()
        assertNull(host.glances.values[KIND_ALARM])
        module.stop()
        book.add("Third")
        assertEquals(GlanceValue(GlyphId.LIST, "2"), host.glances.values[KIND_OPEN], "published after stop")
    }

    @Test
    fun `SAT-DT-264-01 the title canary reaches no port, no glance, no log line and no file but the sealed store`() {
        val rig = StoreRig(dir)
        val title = canary()
        val book = rig.book()
        val module = module(book)
        val host = FakeModuleHost(module.manifest)
        module.start(host.context)
        book.add(title, now.plusDays(1))
        book.add("$title-2")
        book.edit { it.tick(2) }
        module.widget?.card(8)
        module.refresh()
        assertEquals(listOf(KIND_ALARM, KIND_OPEN), host.calls.map { it.removePrefix("glances.publish ") }.distinct())
        assertFalse(host.calls.any { it.startsWith("http.") || it.startsWith("server.") }, host.calls.toString())
        (
            host.calls + rig.lines +
                host.glances.values.values
                    .map { it.toString() }
        ).forEach {
            assertFalse(it.contains(title), it)
        }
        rig.files().forEach { (path, bytes) -> assertFalse(String(bytes, Charsets.ISO_8859_1).contains(title), path) }
    }

    @Test
    fun `the no-argument module only declares, publishes the empty forms and has no widget`() {
        val module = TodoModule()
        val host = FakeModuleHost(module.manifest)
        module.start(host.context)
        assertNull(module.widget)
        assertEquals(GlanceValue(GlyphId.LIST, "0"), host.glances.values[KIND_OPEN])
    }
}
