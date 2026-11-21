// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.shell.kit.PluginIcons
import app.hudcompanion.shell.kit.StatusCard
import app.hudcompanion.ui.PageId
import app.hudcompanion.ui.pages.HOME_PLUGINS
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/**
 * The Home tile grid (operator 2026-11-15, verbatim in meaning: the plugin tile is the same as the glasses tile, half
 * the width and tall, not full width): the glasses tile first, the plugin tiles next, two per row.
 */
class HomeTileGridTest {
    @Test
    fun `the grid has two columns`() {
        assertEquals(2, StatusCard.COLUMNS)
    }

    @Test
    fun `the glasses tile and the To-do tile share the first row, glasses first`() {
        assertEquals(listOf(listOf(0, 1)), HomeTileGrid.rows(2, oneColumn = false))
    }

    @Test
    fun `a third tile starts the next row alone in the start half`() {
        assertEquals(listOf(listOf(0, 1), listOf(2)), HomeTileGrid.rows(3, oneColumn = false))
        assertEquals(listOf(listOf(0, 1), listOf(2, 3), listOf(4)), HomeTileGrid.rows(5, oneColumn = false))
    }

    @Test
    fun `the glasses tile alone keeps the start half`() {
        assertEquals(listOf(listOf(0)), HomeTileGrid.rows(1, oneColumn = false))
    }

    @Test
    fun `the one-column mode gives every tile its own row in the same order`() {
        assertEquals(listOf(listOf(0), listOf(1), listOf(2)), HomeTileGrid.rows(3, oneColumn = true))
    }

    @Test
    fun `the order is never changed`() {
        assertEquals((0 until 7).toList(), HomeTileGrid.rows(7, oneColumn = false).flatten())
    }

    @Test
    fun `To-do list is the first plugin tile and opens its page`() {
        assertEquals(PageId.TODO, HOME_PLUGINS.first().page)
    }

    @Test
    fun `the To-do tile has the To-do icon`() {
        assertSame(PluginIcons.TODO, HOME_PLUGINS.first().icon)
        assertNotNull(HOME_PLUGINS.first().icon)
    }
}
