// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

/**
 * The list in memory over its [store]: the one writer (SAT-DT-264-06). The PD-07 editor (T1.264b) is its only caller
 * that edits; no frame, skill or voice path reaches it in v1. Listeners hear every change (an edit or a wipe).
 *
 * One book per process (SEC S1): a second book over the same store would re-save its old list after a wipe. The app's
 * composition root builds the only one and hands it to the revocation's step-5 hook (which calls [wipe]), the
 * module's widget and the PD-07 page.
 */
public class TodoBook(
    private val store: TodoStore,
) {
    private var current: TodoList = store.load()
    private val listeners = mutableListOf<() -> Unit>()

    public val list: TodoList
        @Synchronized get() = current

    @Synchronized
    public fun onChange(listener: () -> Unit) {
        listeners += listener
    }

    /** Applies [change] to the list and stores the result; a list that could not be stored is refused, not kept. */
    public fun edit(change: (TodoList) -> Edit): Edit {
        val result =
            synchronized(this) {
                val edit = change(current)
                when {
                    edit !is Edit.Done -> edit
                    !store.save(edit.list) -> Edit.Refused(Refusal.NOT_STORED)
                    else -> edit.also { current = it.list }
                }
            }
        if (result is Edit.Done) notifyListeners()
        return result
    }

    /**
     * Wipes the store and forgets the list in memory; true when nothing is left on disk. The revocation's step 5 runs
     * it after the revoked flag is stored, so a wipe cut by a crash is repeated at the next start (SAT-DT-264-03).
     */
    public fun wipe(): Boolean {
        val done =
            synchronized(this) {
                current = TodoList.EMPTY
                store.wipe()
            }
        notifyListeners()
        return done
    }

    private fun notifyListeners() = synchronized(this) { listeners.toList() }.forEach { it() }
}
