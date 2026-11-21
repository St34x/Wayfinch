// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import app.hudcompanion.modules.todo.KIND_ALARM
import app.hudcompanion.modules.todo.KIND_OPEN
import app.hudcompanion.modules.todo.NextAlarm
import app.hudcompanion.modules.todo.Refusal
import app.hudcompanion.modules.todo.TodoList
import app.hudcompanion.modules.todo.add
import app.hudcompanion.modules.todo.canary
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDateTime

/**
 * SEC S1 (= REV R1) and the app-level re-proof of SAT-DT-264-03: the app wiring builds one book, and the revocation
 * hook, the module's widget and the PD-07 page (the entry's book) all hold it, so nothing re-saves the wiped list.
 */
class TodoEntryOneBookTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `after the revocation no holder shows or re-saves an old item and the reopened store is empty`() {
        val rig = EntryRig(dir)
        val (titles, oldId) = rig.entry.book.seed()
        assertEquals(
            emptyList<Any>(),
            rig.seq.sequence
                .run()
                .failures,
        )
        val widget = checkNotNull(rig.entry.module.widget)
        assertEquals(emptyList<String>(), widget.card(4).rows + widget.full().rows)
        rig.entry.module.refresh()
        assertEquals(
            Refusal.NO_SUCH_ITEM,
            rig.entry.book
                .edit { it.tick(oldId) }
                .refusal(),
        )
        assertEquals(
            Refusal.NO_SUCH_ITEM,
            rig.entry.book
                .edit { it.move(oldId, 0) }
                .refusal(),
        )
        assertEquals(TodoList.EMPTY, rig.reopened().list)
        val fresh = canary()
        rig.entry.book.add(fresh)
        assertEquals(
            listOf(fresh),
            rig
                .reopened()
                .list.items
                .map { it.title },
            "an old item came back: $titles",
        )
        assertTrue(rig.sealer.destroyed.not(), "the new item has a new key")
    }

    @Test
    fun `the hook the wiring registers wipes the same book the widget reads`() {
        val rig = EntryRig(dir)
        rig.entry.book.seed()
        assertEquals(
            2,
            rig.entry.module.widget
                ?.card(4)
                ?.rows
                ?.size,
        )
        rig.seq.sequence.onSignal(true)
        assertEquals(TodoList.EMPTY, rig.entry.book.list)
        assertTrue(rig.sealer.destroyed)
        assertEquals(
            emptyList<String>(),
            rig.entry.module.widget
                ?.full()
                ?.rows,
        )
    }

    @Test
    fun `a wiring built while the revoked flag is set wipes the store before anything reads it`() {
        val first = EntryRig(dir)
        first.entry.book.seed()
        val late = EntryRig(dir, sealer = first.sealer, revoked = true)
        assertEquals(TodoList.EMPTY, late.entry.book.list)
        assertEquals(TodoList.EMPTY, late.reopened().list)
        assertTrue(first.sealer.destroyed)
    }

    @Test
    fun `glances and revocation log lines carry a time and a count, never a title`() {
        val alarm = LocalDateTime.of(2026, 11, 13, 7, 0)
        val rig = EntryRig(dir, alarm = NextAlarm { alarm })
        val recorder = RecordingPort()
        rig.entry.module.start(contextWith(rig.entry.glances))
        val (titles, _) = rig.entry.book.seed()
        rig.entry.glances.drainTo(recorder)
        rig.seq.sequence.run()
        rig.entry.onAlarmChanged()
        rig.entry.glances.drainTo(recorder)
        val texts = recorder.seen.map { (kind, value) -> "$kind=${value?.text}" }
        assertEquals(listOf("$KIND_ALARM=07:00", "$KIND_OPEN=2", "$KIND_ALARM=07:00", "$KIND_OPEN=0"), texts)
        (texts + rig.seq.lines).forEach { line -> titles.forEach { assertFalse(line.contains(it), line) } }
    }
}
