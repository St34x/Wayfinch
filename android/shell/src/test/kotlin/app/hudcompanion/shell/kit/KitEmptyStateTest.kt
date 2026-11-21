// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The one empty state: words only, a button only when the spec carries an action of its own. */
class KitEmptyStateTest {
    private val action = KitAction(KitButtonSpec("Create note")) {}

    @Test
    fun `a spec with a title only draws no body line and no button`() {
        val spec = KitEmptySpec("Nothing to do")
        assertEquals(EmptyParts(hasBody = false, hasAction = false), emptyParts(spec))
        assertNull(spec.body)
        assertNull(spec.action)
    }

    @Test
    fun `a title and a body draw the two lines and still no button`() {
        val parts = emptyParts(KitEmptySpec("Nothing to do", "Add an item in the field above."))
        assertEquals(EmptyParts(hasBody = true, hasAction = false), parts)
    }

    @Test
    fun `an empty body string draws no body line`() {
        assertFalse(emptyParts(KitEmptySpec("Nothing to do", "")).hasBody)
    }

    @Test
    fun `a button is drawn only when the spec has an action`() {
        assertTrue(emptyParts(KitEmptySpec("Create a new note", "Capture your thoughts.", action)).hasAction)
        assertFalse(emptyParts(KitEmptySpec("Create a new note", "Capture your thoughts.")).hasAction)
    }

    @Test
    fun `the spec has a title, a body and an action and no picture slot`() {
        val fields =
            KitEmptySpec::class.java.declaredFields
                .map { it.name }
                .filter { !it.startsWith('$') } // the compose plugin adds a `$stable` marker field
                .toSet()
        assertEquals(setOf("title", "body", "action"), fields)
    }

    @Test
    fun `the heading is 22 over 28 and the grey line 16 over 24 with 32 dp of room and 8 between`() {
        assertEquals(22, KitGeometry.EMPTY_TITLE_SP)
        assertEquals(28, KitGeometry.EMPTY_TITLE_LINE_SP)
        assertEquals(16, KitGeometry.EMPTY_BODY_SP)
        assertEquals(24, KitGeometry.EMPTY_BODY_LINE_SP)
        assertEquals(32, KitGeometry.EMPTY_ROOM_DP)
        assertEquals(8, KitGeometry.EMPTY_GAP_DP)
    }
}
