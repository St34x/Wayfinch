// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import java.time.LocalDateTime

/** The longest title the list keeps (SAT-DT-264-05). */
public const val MAX_TITLE: Int = 120

/** The most items the list holds, done ones included (SAT-DT-264-05). */
public const val MAX_ITEMS: Int = 50

/** One to-do: [id] is the list's own, [due] an optional local due time, [done] ticked (then hidden everywhere). */
public data class TodoItem(
    public val id: Long,
    public val title: String,
    public val done: Boolean = false,
    public val due: LocalDateTime? = null,
)

/** Why the list refused a change; the editor (T1.264b) shows a message for each. */
public enum class Refusal { TITLE_BLANK, TITLE_TOO_LONG, LIST_FULL, NO_SUCH_ITEM, NOT_STORED }

/** The answer to an edit: the new list, or why nothing changed. */
public sealed interface Edit {
    public data class Done(
        public val list: TodoList,
    ) : Edit

    public data class Refused(
        public val reason: Refusal,
    ) : Edit
}

/** The list in the user's order. Immutable: every change returns a new list or a refusal; the caps always hold. */
public class TodoList(
    items: List<TodoItem>,
) {
    public val items: List<TodoItem> = items.toList()

    init {
        require(this.items.size <= MAX_ITEMS && this.items.all { titleRefusal(it.title) == null }) { "caps" }
    }

    /** The items still to do, in order: what the card, the full view and the `todo.open` glance count. */
    public val open: List<TodoItem> get() = items.filterNot { it.done }

    public fun add(
        title: String,
        due: LocalDateTime? = null,
    ): Edit {
        val refusal = titleRefusal(title) ?: Refusal.LIST_FULL.takeIf { items.size >= MAX_ITEMS }
        val id = (items.maxOfOrNull { it.id } ?: 0L) + 1
        return refusal?.let { Edit.Refused(it) } ?: Edit.Done(TodoList(items + TodoItem(id, title.trim(), due = due)))
    }

    public fun tick(id: Long): Edit = change(id) { list, i -> list.apply { set(i, get(i).copy(done = true)) } }

    public fun delete(id: Long): Edit = change(id) { list, i -> list.apply { removeAt(i) } }

    /** Moves item [id] to [index] (cut to the list's bounds), as a drag on the phone does. */
    public fun move(
        id: Long,
        index: Int,
    ): Edit = change(id) { list, i -> list.apply { add(index.coerceIn(0, size - 1), removeAt(i)) } }

    private fun change(
        id: Long,
        edit: (MutableList<TodoItem>, Int) -> List<TodoItem>,
    ): Edit {
        val i = items.indexOfFirst { it.id == id }
        return if (i < 0) Edit.Refused(Refusal.NO_SUCH_ITEM) else Edit.Done(TodoList(edit(items.toMutableList(), i)))
    }

    override fun equals(other: Any?): Boolean = other is TodoList && other.items == items

    override fun hashCode(): Int = items.hashCode()

    public companion object {
        public val EMPTY: TodoList = TodoList(emptyList())

        /** Null when [title] may be stored: not blank, at most [MAX_TITLE] characters after trimming. */
        public fun titleRefusal(title: String): Refusal? =
            when {
                title.isBlank() -> Refusal.TITLE_BLANK
                title.trim().length > MAX_TITLE -> Refusal.TITLE_TOO_LONG
                else -> null
            }
    }
}
