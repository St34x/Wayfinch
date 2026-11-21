// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/** One entry of ours on the vendor dashboard's reminders card: a stable [uid] (above 0) and its [title]. */
public data class WidgetEntry(
    public val uid: Long,
    public val title: String,
)

/**
 * The app's list of widget entries (operator order 2026-11-16): the app's process list is fed by the phone's to-do
 * list through [replace] (the to-do widget feed); the default [TEST] list is the tests' and the debug row's entry.
 * The widget run sends it on every connect and on every change; a tick on the glasses reports an entry done by its uid,
 * and [done] removes it. An entry is not taken when its uid is outside 1 until the uid of [NO_TASKS] (the item uid
 * is an int32, even-g2-protocol `apps/quicklist.py:49`), its title is blank, or its uid is already in the list
 * (open-g2-hub `hub/routes/tasks.py:40-53`: blank titles dropped, uids above 0). Thread-safe; [onChange] runs on the
 * caller's thread after each change, outside the list's lock.
 */
public class WidgetEntries(
    initial: List<WidgetEntry> = listOf(TEST),
) {
    private val lock = Any()
    private val items = mutableListOf<WidgetEntry>()

    /** The widget run's hook (the newest adapter installs it); null = no run hears the changes. */
    @Volatile
    internal var onChange: (() -> Unit)? = null

    /**
     * The dashboard widget order the run sends, Reminders (4) at its position; without 4 while the list is empty. No
     * reference shows a read-back of the glasses' own widget order, so this is the order we last sent: `[4]` (T1.457).
     */
    @Volatile
    internal var order: List<Int> = listOf(WidgetFrames.REMINDERS)

    init {
        initial.forEach(::take)
    }

    /** The entries in their order, a copy. */
    public fun all(): List<WidgetEntry> = synchronized(lock) { items.toList() }

    /** The entry [uid] was ticked done on the glasses: it leaves the list. False when the list had no such entry. */
    public fun done(uid: Long): Boolean {
        val removed = synchronized(lock) { items.removeAll { it.uid == uid } }
        if (removed) onChange?.invoke()
        return removed
    }

    /** [entry] goes to the end of the list; false (no change) when it is not taken (see the class comment). */
    public fun add(entry: WidgetEntry): Boolean {
        val added = synchronized(lock) { take(entry) }
        if (added) onChange?.invoke()
        return added
    }

    /**
     * The whole list becomes [next] in its order, each entry taken by the [add] rules (the to-do widget feed: the
     * phone's to-do list replaces it on every change); true and one [onChange] only when the list differs from before.
     */
    public fun replace(next: List<WidgetEntry>): Boolean {
        val changed =
            synchronized(lock) {
                val before = items.toList()
                items.clear()
                next.forEach(::take)
                items != before
            }
        if (changed) onChange?.invoke()
        return changed
    }

    private fun take(entry: WidgetEntry): Boolean {
        val ok = entry.uid in 1 until NO_TASKS.uid && entry.title.isNotBlank() && items.none { it.uid == entry.uid }
        if (ok) items += entry
        return ok
    }

    public companion object {
        /** The test entry of the widget experiment (T1.457), uid 1. */
        public val TEST: WidgetEntry = WidgetEntry(1, WidgetFrames.TITLE)

        /** The one entry `widget.empty_mode` = `no_tasks` sends while the list is empty; its uid is no entry's. */
        public val NO_TASKS: WidgetEntry = WidgetEntry(Int.MAX_VALUE.toLong(), "No tasks")
    }
}
