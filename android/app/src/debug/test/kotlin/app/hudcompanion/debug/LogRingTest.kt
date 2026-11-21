// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The About screen appends through [LogRing.tryAppend]: a ring that cannot be written must not throw into it. */
class LogRingTest {
    private val event = LogEvent(1000, LogEvent.Kind.ABOUT_OPEN, 0)

    @Test
    fun `tryAppend writes the event and says so`(
        @TempDir dir: File,
    ) {
        val ring = LogRing(File(dir, RING_FILE))
        assertTrue(ring.tryAppend(event))
        assertEquals(listOf(event), ring.events())
    }

    @Test
    fun `tryAppend returns false when the ring's directory is missing`(
        @TempDir dir: File,
    ) {
        val ring = LogRing(File(dir, "missing/$RING_FILE"))
        assertFalse(ring.tryAppend(event))
        assertEquals(emptyList<LogEvent>(), ring.events())
    }

    @Test
    fun `tryAppend returns false when the ring file cannot be replaced`(
        @TempDir dir: File,
    ) {
        val blocked = File(dir, RING_FILE).apply { mkdir() }
        File(blocked, "keep").writeText("x")
        assertFalse(LogRing(blocked).tryAppend(event))
        assertTrue(blocked.isDirectory)
    }
}
