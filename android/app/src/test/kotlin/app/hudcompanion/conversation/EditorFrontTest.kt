// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The reply notifier's view of the message editor (COMPOSER-EXPAND): open = the chat is not in front. */
class EditorFrontTest {
    @AfterEach
    fun close() {
        EditorFront.open = false
    }

    @Test
    fun `the editor is closed at the start and the app in front counts as in front`() {
        assertFalse(EditorFront.open)
        assertTrue(EditorFront.front(visible = true))
        assertFalse(EditorFront.front(visible = false))
    }

    @Test
    fun `an open editor counts the app as not in front, so an answer still raises the notification`() {
        EditorFront.open = true
        assertFalse(EditorFront.front(visible = true))
        assertFalse(EditorFront.front(visible = false))
        EditorFront.open = false
        assertEquals(true, EditorFront.front(visible = true), "closed again: the chat is looked at as before")
    }
}
