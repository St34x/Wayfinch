// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The plugin tile template (operator review 2026-11-15): every plugin tile is one template fed by data; it shows the
 * plugin's own icon and title and a chevron at the end, and no kind label (the word `Plugin` is gone) and no shared
 * plug glyph.
 */
class PluginTileTest {
    private val todoIcon = PluginIcons.TODO
    private val notesIcon = PluginIcon(KitGlyph.INFO)
    private val todo = PluginTileSpec(title = "To-do list", icon = todoIcon)
    private val notes = PluginTileSpec(title = "Notes", icon = notesIcon)

    private fun fields(type: Class<*>): Set<String> =
        type.declaredFields
            .map { it.name }
            .filterNot { it.startsWith("$") }
            .toSet()

    @Test
    fun `the tile shows only the title, the icon and the chevron - no kind label`() {
        assertEquals(setOf("title", "icon", "chevron"), fields(PluginTileContent::class.java))
        assertEquals(setOf("title", "icon"), fields(PluginTileSpec::class.java))
    }

    @Test
    fun `every plugin tile has the chevron at the end`() {
        assertTrue(pluginTileContent(todo).chevron)
        assertTrue(pluginTileContent(notes).chevron)
    }

    @Test
    fun `the icon comes from the spec`() {
        assertSame(todoIcon, pluginTileContent(todo).icon)
        assertSame(notesIcon, pluginTileContent(notes).icon)
    }

    @Test
    fun `two different plugins get two different icons and titles`() {
        assertNotEquals(pluginTileContent(todo).icon?.glyph, pluginTileContent(notes).icon?.glyph)
        assertNotEquals(pluginTileContent(todo).title, pluginTileContent(notes).title)
    }

    @Test
    fun `the To-do icon is variant B the operator picked - two ticks with a line each on the 16 x 16 grid`() {
        val variantB =
            listOf(
                "................",
                "................",
                "......##........",
                ".##..##..######.",
                "..####..........",
                "...##...........",
                "................",
                "................",
                "................",
                "......##........",
                ".##..##..######.",
                "..####..........",
                "...##...........",
                "................",
                "................",
                "................",
            )
        val glyph = PluginIcons.TODO.glyph
        assertEquals(KitGlyph.TODO, glyph)
        assertEquals(variantB, glyph.shape.rows(filled = false))
        assertEquals(variantB, glyph.shape.rows(filled = true))
        assertEquals(24, glyph.shape.boxDp)
        // planted negative: the other candidates of the sheet and the old stand-ins are not this icon
        val standIns = listOf(KitGlyph.HOME, KitGlyph.CHEVRON, KitGlyph.PLUGINS)
        standIns.forEach { assertNotEquals(variantB, it.shape.rows(filled = false), it.name) }
        assertSame(PluginIcons.TODO, pluginTileContent(PluginTileSpec("To-do list", PluginIcons.TODO)).icon)
    }

    @Test
    fun `there is no default plug glyph - a plugin without an icon shows none`() {
        assertNull(pluginTileContent(PluginTileSpec(title = "Later", icon = null)).icon)
        val glyphs = listOf(todo, notes).mapNotNull { pluginTileContent(it).icon?.glyph }
        assertTrue(KitGlyph.PLUGINS !in glyphs)
    }
}
