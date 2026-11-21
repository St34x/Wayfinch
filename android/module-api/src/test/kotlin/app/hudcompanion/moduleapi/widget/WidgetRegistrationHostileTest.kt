// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.widget

import app.hudcompanion.moduleapi.fake.FakeWidget
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Who may register a widget, with hostile ids and widgets: the surface in the manifest is the only door. */
class WidgetRegistrationHostileTest {
    private val dropped = mutableListOf<String>()
    private val registry = WidgetRegistry { dropped += it }
    private val everyone: (String) -> Boolean = { true }

    private fun refuse(
        id: String,
        widget: Widget = FakeWidget(),
    ): WidgetRefusedException =
        assertThrows(WidgetRefusedException::class.java) { registry.register(plainModule(id), widget) }

    @Test
    fun `a manifest without the surface is refused whatever its id looks like`() {
        val ids = listOf("", " ", "todo", "Todo\n", "a b", "dashboard", "x".repeat(10_000))
        ids.forEach { id -> assertEquals(id, refuse(id).moduleId) }
        assertNull(registry.focused(ids, everyone))
    }

    @Test
    fun `a refusal registers nothing and every refused id is then an unknown id`() {
        refuse("todo")
        assertNull(registry.focused(listOf("todo"), everyone))
        assertEquals(listOf("todo"), dropped)
    }

    @Test
    fun `a refusal leaves the widget already registered under that id in place`() {
        val first = FakeWidget(listOf("first"))
        registry.register(widgetModule("todo"), first)
        refuse("todo", FakeWidget(listOf("second")))
        assertSame(first, registry.focused(listOf("todo"), everyone)?.widget)
        assertEquals(emptyList<String>(), dropped)
    }

    @Test
    fun `a refusal does not call the widget it refused`() {
        val widget = ThrowingWidget()
        refuse("todo", widget)
        assertEquals(0, widget.calls)
    }

    @Test
    fun `a widget whose views throw is registered and focused without either view being called`() {
        val widget = ThrowingWidget()
        registry.register(widgetModule("bad"), widget)
        assertSame(widget, registry.focused(listOf("bad"), everyone)?.widget)
        assertEquals(0, widget.calls)
    }

    @Test
    fun `a widget that ignores the card height is cut where the views are shown`() {
        registry.register(widgetModule("big"), OversizedWidget(1_000))
        val widget = registry.focused(listOf("big"), everyone)?.widget ?: error("no widget focused")
        assertEquals(3, widget.card(3).shown(3).size)
        assertEquals(MAX_CARD_LINES, widget.card(Int.MAX_VALUE).shown(Int.MAX_VALUE).size)
        assertEquals(MAX_FULL_ROWS, widget.full().shown().size)
    }

    @Test
    fun `the focused widget is the first listed, not the first registered`() {
        val widgets = List(50) { FakeWidget(listOf("row $it")) }
        widgets.forEachIndexed { i, w -> registry.register(widgetModule("m$i"), w) }
        val reversed = List(50) { "m${49 - it}" }
        val focused = registry.focused(reversed, everyone)
        assertEquals("m49", focused?.moduleId)
        assertSame(widgets[49], focused?.widget)
    }

    @Test
    fun `one widget instance registered for two modules is focused by the id that is listed`() {
        val shared = FakeWidget(listOf("shared"))
        registry.register(widgetModule("a"), shared)
        registry.register(widgetModule("b"), shared)
        assertEquals("b", registry.focused(listOf("b", "a"), everyone)?.moduleId)
        assertEquals("a", registry.focused(listOf("a", "b"), everyone)?.moduleId)
    }

    @Test
    fun `forgetting an id that was never registered, or a 10000 character id, changes nothing`() {
        val todo = FakeWidget(listOf("todo"))
        registry.register(widgetModule("todo"), todo)
        registry.unregister("never-there")
        registry.unregister("")
        registry.unregister("x".repeat(10_000))
        assertSame(todo, registry.focused(listOf("todo"), everyone)?.widget)
    }

    @Test
    fun `a module that was forgotten can register again`() {
        val again = FakeWidget(listOf("again"))
        registry.register(widgetModule("todo"), FakeWidget())
        registry.unregister("todo")
        registry.register(widgetModule("todo"), again)
        assertSame(again, registry.focused(listOf("todo"), everyone)?.widget)
        assertTrue(dropped.isEmpty())
    }
}
