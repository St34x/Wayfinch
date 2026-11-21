// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** T1.379b AC-08: the snackbar's life, with a fake clock the test runs by hand. */
class KitSnackbarStateTest {
    private val waits = mutableListOf<Long>()
    private val timers = mutableListOf<Runnable>()
    private val cancelled = mutableListOf<Int>()
    private val shown = mutableListOf<KitSnackbarSpec?>()
    private val ends = mutableListOf<KitSnackbarResult>()
    private val state =
        KitSnackbarState { millis, task ->
            waits += millis
            timers += task
            val id = timers.size - 1
            ({ cancelled += id })
        }
    private val first = KitSnackbarSpec("Saved", "Undo")
    private val second = KitSnackbarSpec("Sent")

    init {
        state.onChange = { shown += it }
    }

    @Test
    fun `it waits the 6 seconds and then ends as timed out`() {
        state.show(first) { ends += it }
        assertEquals(first, state.current)
        assertEquals(listOf(6_000L), waits)
        assertEquals(emptyList<KitSnackbarResult>(), ends)
        timers.single().run()
        assertEquals(listOf(KitSnackbarResult.TIMED_OUT), ends)
        assertNull(state.current)
        assertEquals(listOf(first, null), shown)
    }

    @Test
    fun `a tap on the action ends it at once with the action and stops the timer`() {
        state.show(first) { ends += it }
        state.action()
        assertEquals(listOf(KitSnackbarResult.ACTION), ends)
        assertEquals(listOf(0), cancelled)
        assertNull(state.current)
    }

    @Test
    fun `dismiss ends it as dismissed`() {
        state.show(first) { ends += it }
        state.dismiss()
        assertEquals(listOf(KitSnackbarResult.DISMISSED), ends)
        assertNull(state.current)
    }

    @Test
    fun `a newer snackbar replaces the one on screen and the old one ends dismissed`() {
        state.show(first) { ends += it }
        state.show(second) { ends += it }
        assertEquals(listOf(KitSnackbarResult.DISMISSED), ends)
        assertEquals(second, state.current)
        assertEquals(listOf(0), cancelled)
        assertEquals(listOf<KitSnackbarSpec?>(first, second), shown)
        state.action()
        assertEquals(listOf(KitSnackbarResult.DISMISSED, KitSnackbarResult.ACTION), ends)
    }

    @Test
    fun `the timer of a replaced snackbar does not end the newer one`() {
        state.show(first) { ends += it }
        state.show(second) { ends += it }
        timers.first().run() // a clock that ignored the cancel
        assertEquals(second, state.current)
    }

    @Test
    fun `an action with nothing on screen does nothing`() {
        state.action()
        state.dismiss()
        assertNull(state.current)
        assertEquals(emptyList<KitSnackbarSpec?>(), shown)
    }
}
