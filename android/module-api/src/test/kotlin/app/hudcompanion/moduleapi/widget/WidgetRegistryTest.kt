// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.widget

import app.hudcompanion.moduleapi.fake.FakeWidget
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Who may register a widget, and which registered widget the card slot shows. */
class WidgetRegistryTest {
    private val dropped = mutableListOf<String>()
    private val registry = WidgetRegistry { dropped += it }
    private val todo = FakeWidget(listOf("Buy milk"))
    private val second = FakeWidget(listOf("Second"))
    private val everyone: (String) -> Boolean = { true }

    @Test
    fun `a module without the widget surface cannot register a widget`() {
        val refused = assertThrows(WidgetRefusedException::class.java) { registry.register(plainModule("todo"), todo) }
        assertEquals("todo", refused.moduleId)
        assertEquals("widget refused: todo", refused.message)
        assertNull(registry.focused(listOf("todo"), everyone))
        assertEquals(listOf("todo"), dropped)
    }

    @Test
    fun `a module that declares the surface registers and is focused`() {
        registry.register(widgetModule("todo"), todo)
        val focused = registry.focused(listOf("todo"), everyone)
        assertEquals("todo", focused?.moduleId)
        assertSame(todo, focused?.widget)
        assertEquals(emptyList<String>(), dropped)
    }

    @Test
    fun `a second widget listed first is focused with no other change`() {
        registry.register(widgetModule("todo"), todo)
        assertEquals("todo", registry.focused(listOf("todo"), everyone)?.moduleId)
        registry.register(widgetModule("notes"), second)
        assertEquals("todo", registry.focused(listOf("todo", "notes"), everyone)?.moduleId)
        val focused = registry.focused(listOf("notes", "todo"), everyone)
        assertEquals("notes", focused?.moduleId)
        assertSame(second, focused?.widget)
    }

    @Test
    fun `an unknown id is dropped with one log line, the next listed widget is focused`() {
        registry.register(widgetModule("todo"), todo)
        assertEquals("todo", registry.focused(listOf("ghost", "todo"), everyone)?.moduleId)
        assertEquals(listOf("ghost"), dropped)
    }

    @Test
    fun `an unknown id after the focused one is dropped too, and an id listed twice is logged once`() {
        registry.register(widgetModule("todo"), todo)
        assertEquals("todo", registry.focused(listOf("todo", "ghost", "ghost", "todo"), everyone)?.moduleId)
        assertEquals(listOf("ghost"), dropped)
    }

    @Test
    fun `only unknown ids focus nothing and each is logged`() {
        assertNull(registry.focused(listOf("a", "b"), everyone))
        assertEquals(listOf("a", "b"), dropped)
    }

    @Test
    fun `an empty list focuses nothing and logs nothing`() {
        registry.register(widgetModule("todo"), todo)
        assertNull(registry.focused(emptyList(), everyone))
        assertEquals(emptyList<String>(), dropped)
    }

    @Test
    fun `a module that is off is skipped without a log line`() {
        registry.register(widgetModule("todo"), todo)
        registry.register(widgetModule("notes"), second)
        val notesOff: (String) -> Boolean = { it != "notes" }
        assertEquals("todo", registry.focused(listOf("notes", "todo"), notesOff)?.moduleId)
        assertNull(registry.focused(listOf("notes"), notesOff))
        assertEquals(emptyList<String>(), dropped)
    }

    @Test
    fun `an unregistered widget is no longer focused and counts as unknown`() {
        registry.register(widgetModule("todo"), todo)
        registry.unregister("todo")
        registry.unregister("never-there")
        assertNull(registry.focused(listOf("todo"), everyone))
        assertEquals(listOf("todo"), dropped)
    }

    @Test
    fun `registering again replaces the widget of that module`() {
        registry.register(widgetModule("todo"), todo)
        registry.register(widgetModule("todo"), second)
        assertSame(second, registry.focused(listOf("todo"), everyone)?.widget)
    }

    @Test
    fun `a hostile id is cut to 128 characters in the log line`() {
        val long = "x".repeat(10_000)
        registry.focused(listOf(long), everyone)
        assertEquals(1, dropped.size)
        assertTrue(dropped.single().length == 128)
    }
}
