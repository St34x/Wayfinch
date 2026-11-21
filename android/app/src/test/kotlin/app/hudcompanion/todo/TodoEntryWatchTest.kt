// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import app.hudcompanion.modules.todo.NextAlarm
import app.hudcompanion.modules.todo.add
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDateTime

/** What the PD-07 page hears from the entry (T1.264b): list changes, the wipe and the next-alarm broadcast. */
class TodoEntryWatchTest {
    @TempDir
    lateinit var dir: File

    private var alarm: LocalDateTime? = null

    private fun rig() = EntryRig(dir, alarm = NextAlarm { alarm })

    @Test
    fun `a watcher hears an edit, the revocation's wipe and the alarm change`() {
        val rig = rig()
        var heard = 0
        rig.entry.watch { heard++ }
        rig.entry.book.add("one")
        assertEquals(1, heard)
        rig.seq.sequence.run()
        assertEquals(2, heard)
        rig.entry.onAlarmChanged()
        assertEquals(3, heard)
    }

    @Test
    fun `a stopped watcher hears nothing and the others still do`() {
        val rig = rig()
        var gone = 0
        var kept = 0
        val stop = rig.entry.watch { gone++ }
        rig.entry.watch { kept++ }
        stop()
        rig.entry.book.add("one")
        rig.entry.onAlarmChanged()
        assertEquals(0, gone)
        assertEquals(2, kept)
    }

    @Test
    fun `next alarm reads the phone's alarm each time it is asked`() {
        val rig = rig()
        assertEquals(null, rig.entry.nextAlarm())
        alarm = LocalDateTime.of(2026, 11, 14, 7, 0)
        assertEquals(alarm, rig.entry.nextAlarm())
        alarm = null
        assertEquals(null, rig.entry.nextAlarm())
    }
}
