// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.widget

import app.hudcompanion.moduleapi.fake.FakeWidget
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Which listed module the card shows, and what is logged for the ids that are dropped. */
class FocusedWidgetChoiceTest {
    private val dropped = mutableListOf<String>()
    private val registry = WidgetRegistry { dropped += it }
    private val everyone: (String) -> Boolean = { true }

    private fun register(vararg ids: String) =
        ids.forEach { registry.register(widgetModule(it), FakeWidget(listOf(it))) }

    @Test
    fun `the same module listed twice is focused once and logs nothing`() {
        register("todo")
        assertEquals("todo", registry.focused(listOf("todo", "todo"), everyone)?.moduleId)
        assertEquals(emptyList<String>(), dropped)
    }

    @Test
    fun `an enabled test that says yes to an unregistered id still drops it`() {
        register("notes")
        assertNull(registry.focused(listOf("ghost"), everyone))
        assertEquals(listOf("ghost"), dropped)
    }

    @Test
    fun `an enabled set that names unknown ids focuses nothing it does not own`() {
        register("notes")
        val enabled = setOf("ghost", "phantom")
        assertNull(registry.focused(listOf("ghost", "notes", "phantom"), enabled::contains))
        assertEquals(listOf("ghost", "phantom"), dropped)
    }

    @Test
    fun `an enabled set that names a registered module and unknown ones focuses the registered one`() {
        register("notes")
        val enabled = setOf("ghost", "notes")
        assertEquals("notes", registry.focused(listOf("ghost", "notes"), enabled::contains)?.moduleId)
        assertEquals(listOf("ghost"), dropped)
    }

    @Test
    fun `every registered module off focuses nothing and logs nothing`() {
        register("todo", "notes")
        assertNull(registry.focused(listOf("todo", "notes"), { false }))
        assertEquals(emptyList<String>(), dropped)
    }

    @Test
    fun `the first listed module that is on wins over listed modules that are off or unknown`() {
        register("a", "b", "c")
        val focused = registry.focused(listOf("ghost", "a", "b", "c"), { it == "c" || it == "b" })
        assertEquals("b", focused?.moduleId)
        assertEquals(listOf("ghost"), dropped)
    }

    @Test
    fun `an empty list and an empty registry focus nothing and log nothing`() {
        assertNull(registry.focused(emptyList(), everyone))
        register("todo")
        assertNull(registry.focused(emptyList(), everyone))
        assertEquals(emptyList<String>(), dropped)
    }

    @Test
    fun `ids are exact, so case and surrounding spaces name another module`() {
        register("todo")
        val lookalikes = listOf("Todo", " todo", "todo ", "TODO", "tod0")
        assertNull(registry.focused(lookalikes, everyone))
        assertEquals(lookalikes, dropped)
    }

    @Test
    fun `an empty id and a blank id are dropped like any other unknown id`() {
        register("todo")
        assertEquals("todo", registry.focused(listOf("", " ", "todo"), everyone)?.moduleId)
        assertEquals(listOf("", " "), dropped)
    }

    @Test
    fun `the log lines follow the list order and name each unknown id once`() {
        assertNull(registry.focused(listOf("c", "a", "b", "a", "c", "b"), everyone))
        assertEquals(listOf("c", "a", "b"), dropped)
    }

    @Test
    fun `a 10000 character id is logged cut to its first 128 characters`() {
        val hostile = "a" + "b".repeat(9_999)
        registry.focused(listOf(hostile), everyone)
        assertEquals(listOf(hostile.take(128)), dropped)
    }

    @Test
    fun `ids of 127, 128 and 129 characters are cut only past 128`() {
        val ids = listOf(127, 128, 129).map { "z".repeat(it) }
        registry.focused(ids, everyone)
        assertEquals(listOf(127, 128, 128), dropped.map { it.length })
    }

    @Test
    fun `two long ids that differ only after 128 characters give one line each`() {
        val base = "q".repeat(128)
        registry.focused(listOf(base + "1", base + "2"), everyone)
        assertEquals(listOf(base, base), dropped)
    }

    @Test
    fun `every distinct unknown id gets one line however long the list`() {
        register("todo")
        val ids = List(20_000) { "ghost$it" } + "todo"
        assertEquals("todo", registry.focused(ids, everyone)?.moduleId)
        assertEquals(20_000, dropped.size)
        assertEquals(20_000, dropped.toSet().size)
    }

    @Test
    fun `asking again reports the unknown ids again, the focus is not remembered`() {
        register("todo")
        registry.focused(listOf("ghost", "todo"), everyone)
        registry.focused(listOf("ghost", "todo"), everyone)
        assertEquals(listOf("ghost", "ghost"), dropped)
    }

    @Test
    fun `a listed module that failed to register for want of the surface is logged as unknown`() {
        runCatching { registry.register(plainModule("todo"), FakeWidget()) }
        assertNull(registry.focused(listOf("todo"), everyone))
        assertEquals(listOf("todo"), dropped)
    }

    @Test
    fun `the focus follows the enabled answer of each call`() {
        register("a", "b")
        val on = mutableSetOf("a", "b")
        assertEquals("a", registry.focused(listOf("a", "b"), on::contains)?.moduleId)
        on -= "a"
        assertEquals("b", registry.focused(listOf("a", "b"), on::contains)?.moduleId)
        on -= "b"
        assertNull(registry.focused(listOf("a", "b"), on::contains))
        on += "a"
        assertEquals("a", registry.focused(listOf("a", "b"), on::contains)?.moduleId)
        assertEquals(emptyList<String>(), dropped)
    }

    @Test
    fun `choosing a widget asks it for nothing and keeps its instance`() {
        val widget = FakeWidget(listOf("row"), listOf("page"))
        registry.register(widgetModule("todo"), widget)
        assertSame(widget, registry.focused(listOf("todo"), everyone)?.widget)
        assertEquals(emptyList<Int>(), widget.cardCalls)
    }

    @Test
    fun `the list handed over is neither changed nor kept`() {
        register("a", "b")
        val cards = mutableListOf("b", "a", "b", "ghost")
        registry.focused(cards, everyone)
        assertEquals(listOf("b", "a", "b", "ghost"), cards)
        cards.clear()
        cards += "a"
        assertEquals("a", registry.focused(cards, everyone)?.moduleId)
        assertTrue(dropped.all { it == "ghost" })
    }
}
