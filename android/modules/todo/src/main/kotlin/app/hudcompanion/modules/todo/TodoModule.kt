// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import app.hudcompanion.moduleapi.BatteryClass
import app.hudcompanion.moduleapi.BrokerIds
import app.hudcompanion.moduleapi.Module
import app.hudcompanion.moduleapi.ModuleContext
import app.hudcompanion.moduleapi.ModuleManifest
import app.hudcompanion.moduleapi.Region
import app.hudcompanion.moduleapi.glance.GlanceClass
import app.hudcompanion.moduleapi.glance.GlanceSpec
import app.hudcompanion.moduleapi.widget.WidgetSpec
import java.time.LocalDateTime

/** The glance of the next alarm's time. */
public const val KIND_ALARM: String = "todo.next-alarm"

/** The glance of the number of open items. */
public const val KIND_OPEN: String = "todo.open"

/**
 * The manifest (SAT-DT-264-04): no host, no permission (the system's next-alarm read needs none), the clock as the one
 * broker read (due lines), the card surface (`widget`, `main` region) and two short glances. The store and the next
 * alarm are the module's own reads, named in the privacy note.
 */
public val TODO_MANIFEST: ModuleManifest =
    ModuleManifest(
        id = "todo",
        version = "0.1.0",
        nameKey = "module_todo_name",
        summaryKey = "module_todo_summary",
        iconKey = "ic_module_todo",
        category = "productivity",
        reads = listOf(BrokerIds.CLOCK),
        readReasonKeys = mapOf(BrokerIds.CLOCK to "module_todo_reason_clock"),
        regions = listOf(Region.MAIN),
        batteryClass = BatteryClass.EVENT,
        privacyNoteKey = "module_todo_privacy",
        glances =
            listOf(
                GlanceSpec(KIND_ALARM, GlanceClass.SHORT, "module_todo_glance_alarm"),
                GlanceSpec(KIND_OPEN, GlanceClass.SHORT, "module_todo_glance_open"),
            ),
        widget = WidgetSpec("module_todo_widget_name"),
    )

/**
 * The `todo` module. The host builds it with the [book] over the sealed store and the [alarm] source, registers
 * [widget] with the widget registry and the book's wipe with the revocation sequence. The no-argument form (no
 * book) only declares the manifest, for the `docs/modules.md` generator; it publishes empty glances.
 */
public class TodoModule(
    private val book: TodoBook? = null,
    private val alarm: NextAlarm = NextAlarm { null },
    private val now: () -> LocalDateTime = LocalDateTime::now,
) : Module {
    override val manifest: ModuleManifest = TODO_MANIFEST

    @Volatile
    private var context: ModuleContext? = null

    /** The card and full view for `dashboard.cards`; null without a book. */
    public val widget: TodoWidget? = book?.let { TodoWidget(it, alarm, now) }

    init {
        book?.onChange { refresh() }
    }

    override fun start(ctx: ModuleContext) {
        context = ctx
        refresh()
    }

    override fun stop() {
        context = null
    }

    /** Publishes both glances again (a list change, or the host's next-alarm change broadcast). */
    public fun refresh() {
        val ctx = context ?: return
        publishGlances(ctx.glances, book?.list ?: TodoList.EMPTY, alarm.next())
    }
}
