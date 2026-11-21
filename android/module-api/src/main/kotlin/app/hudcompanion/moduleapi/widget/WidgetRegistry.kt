// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.widget

import app.hudcompanion.moduleapi.MAX_TEXT
import app.hudcompanion.moduleapi.ModuleManifest

/** What registering a widget for a module whose manifest does not declare the `widget` surface raises. */
public class WidgetRefusedException(
    public val moduleId: String,
) : RuntimeException("widget refused: $moduleId")

/** Where [WidgetRegistry] reports a card id it dropped: one call per dropped id, the id cut to 128 characters. */
public fun interface CardLog {
    public fun dropped(id: String)
}

/** The widget the card slot shows: the module [moduleId] and what it supplies. */
public data class FocusedWidget(
    public val moduleId: String,
    public val widget: Widget,
)

/**
 * The host's widgets, one per module id, and the choice of the focused one. Pure and single-threaded: the core calls
 * it from one place. The registry (T1.155c) hands over the manifest it validated, so the id is the module's own.
 */
public class WidgetRegistry(
    private val log: CardLog,
) {
    private val widgets = linkedMapOf<String, Widget>()

    /** Registers [widget] for the module of [manifest]; throws [WidgetRefusedException] without the surface. */
    public fun register(
        manifest: ModuleManifest,
        widget: Widget,
    ) {
        if (!declaresWidget(manifest)) throw WidgetRefusedException(manifest.id)
        widgets[manifest.id] = widget
    }

    /** Forgets the widget of [moduleId] (module off, revoked or stopped); no effect when there is none. */
    public fun unregister(moduleId: String) {
        widgets.remove(moduleId)
    }

    /**
     * The focused widget: the first module listed in [cards] (`dashboard.cards`) that has a registered widget and for
     * which [enabled] is true, or null. A listed id with no registered widget is dropped with one [CardLog] line (an id
     * listed twice counts once); a registered widget of a module that is off is skipped silently. Call it when the
     * list or the module set changes: every call reports every dropped id again.
     */
    public fun focused(
        cards: List<String>,
        enabled: (String) -> Boolean,
    ): FocusedWidget? {
        val ids = cards.distinct()
        ids.filter { it !in widgets }.forEach { log.dropped(it.take(MAX_TEXT)) }
        val id = ids.firstOrNull { it in widgets && enabled(it) } ?: return null
        return widgets[id]?.let { FocusedWidget(id, it) }
    }
}
