// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import app.hudcompanion.moduleapi.fake.FakeModuleHost
import app.hudcompanion.moduleapi.glance.GlanceClass
import app.hudcompanion.moduleapi.glance.GlanceValue
import app.hudcompanion.moduleapi.glance.GlyphId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDateTime

/** SAT-DT-264-07 and the "glance carries no title" half of SAT-DT-264-01: a time and a count, whatever the titles. */
class GlanceCarriesNoTitleTest {
    @TempDir
    lateinit var dir: File

    private val now = LocalDateTime.of(2026, 11, 11, 12, 0)
    private var alarmAt: LocalDateTime? = LocalDateTime.of(2026, 11, 12, 7, 5, 59)
    private val timeText = Regex("""\d\d:\d\d""")
    private val countText = Regex("""\d{1,2}""")

    private fun started(book: TodoBook): Pair<TodoModule, FakeModuleHost> {
        val module = TodoModule(book, { alarmAt }) { now }
        return module to FakeModuleHost(module.manifest).also { module.start(it.context) }
    }

    private fun assertShape(host: FakeModuleHost) {
        val alarm = host.glances.values[KIND_ALARM]
        val open = host.glances.values[KIND_OPEN]
        if (alarm != null) {
            assertEquals(GlyphId.ALARM, alarm.glyph)
            assertTrue(timeText.matches(alarm.text.orEmpty()), alarm.toString())
            assertTrue(alarm.textAllowed(), alarm.toString())
        }
        assertEquals(GlyphId.LIST, open?.glyph)
        assertTrue(countText.matches(open?.text.orEmpty()), open.toString())
        assertTrue(open?.textAllowed() == true, open.toString())
    }

    @Test
    fun `any title (digits, time, controls, bidi, emoji, full length) never reaches a glance, count is open items`() {
        val titles =
            listOf(
                "12345",
                "07:00",
                "99%",
                "line one\nline two",
                "\u202Eevil",
                "\uD83D\uDE00 smile",
                "<b>x</b>",
                "y".repeat(MAX_TITLE),
            )
        val book = StoreRig(dir).book()
        val (_, host) = started(book)
        var open = 0
        titles.forEachIndexed { n, title ->
            assertTrue(book.edit { it.add(title) } is Edit.Done, title)
            open++
            assertShape(host)
            assertEquals(GlanceValue(GlyphId.LIST, open.toString()), host.glances.values[KIND_OPEN])
            if (n % 2 == 1) {
                val next =
                    book.list.open
                        .first()
                        .id
                book.edit { it.tick(next) }
                open--
                assertEquals(GlanceValue(GlyphId.LIST, open.toString()), host.glances.values[KIND_OPEN])
            }
        }
        val last =
            book.list.items
                .last()
                .id
        book.edit { it.move(last, 0) }
        val first =
            book.list.items
                .first()
                .id
        book.edit { it.delete(first) }
        assertShape(host)
        val count = book.list.open.size
        assertEquals(GlanceValue(GlyphId.LIST, count.toString()), host.glances.values[KIND_OPEN])
    }

    @Test
    fun `the alarm glance shows hours and minutes only, clears with the alarm and a wipe resets the count to zero`() {
        val book = StoreRig(dir).book()
        val (module, host) = started(book)
        assertEquals(GlanceValue(GlyphId.ALARM, "07:05"), host.glances.values[KIND_ALARM])
        alarmAt = LocalDateTime.of(2026, 12, 24, 0, 0)
        module.refresh()
        assertEquals(GlanceValue(GlyphId.ALARM, "00:00"), host.glances.values[KIND_ALARM])
        alarmAt = null
        module.refresh()
        assertNull(host.glances.values[KIND_ALARM])
        book.add("one")
        book.add("two")
        assertEquals(GlanceValue(GlyphId.LIST, "2"), host.glances.values[KIND_OPEN])
        assertTrue(book.wipe())
        assertEquals(GlanceValue(GlyphId.LIST, "0"), host.glances.values[KIND_OPEN])
    }

    @Test
    fun `the manifest declares exactly the two short glances and the module publishes nothing else`() {
        val book = StoreRig(dir).book()
        val (module, host) = started(book)
        assertEquals(listOf(KIND_ALARM, KIND_OPEN), module.manifest.glances.map { it.kind })
        assertEquals("todo.next-alarm", KIND_ALARM)
        assertEquals("todo.open", KIND_OPEN)
        module.manifest.glances.forEach { assertEquals(GlanceClass.SHORT, it.glanceClass) }
        book.add("x")
        book.edit { it.tick(1) }
        module.refresh()
        val calls = host.calls.filter { !it.startsWith("glances.publish") }
        assertEquals(emptyList<String>(), calls)
        assertFalse(host.calls.isEmpty())
    }
}
