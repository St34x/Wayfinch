// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import app.hudcompanion.state.DisplaySource
import app.hudcompanion.state.GlassesMirror
import app.hudcompanion.state.MirrorField

/**
 * One line of the glasses mirror read-out of the About screen (GS-4): the [field] of `GlassesMirror`, its [value]
 * (null = UNKNOWN: no input reported it), the [source] (the input that sets it, or the row of the derived rule that
 * decided) and [ageMs] (now minus the wall time of the value; null = never set since the start or a forget).
 */
internal data class MirrorRow(
    val field: String,
    val value: String?,
    val source: String,
    val ageMs: Long?,
)

/** The words of the read-out (debug string resources); [age] turns whole seconds into the age text. */
internal data class MirrorWords(
    val template: String,
    val unknown: String,
    val never: String,
    val age: (Long) -> String,
)

/** [row] in [words]: the `diag_mirror_row` template with `%1$s` .. `%4$s` replaced (no format, a `%` stays text). */
internal fun MirrorRow.render(words: MirrorWords): String {
    val age = ageMs?.let { words.age(it / MS_PER_S) } ?: words.never
    return listOf(field, value ?: words.unknown, source, age)
        .foldIndexed(words.template) { i, text, part -> text.replace("%${i + 1}\$s", part) }
}

/**
 * The read-out of [mirror] at the wall time [nowMs]: the fields the Home copy reads (display state and its source,
 * screen owner, our page, Even AI phase with text lengths only, battery, charging, link, widget texts). Agent text
 * never shows here: the AI row names the lengths.
 */
internal fun mirrorReadout(
    mirror: GlassesMirror,
    nowMs: Long,
): List<MirrorRow> {
    fun age(field: MirrorField?): Long? = field?.let(mirror::updatedAt)?.let { nowMs - it }
    val decided = mirror.displaySource
    val rule = decided?.let { "$DERIVED ${it.name}" } ?: DERIVED
    val page = mirror.ourPage?.let { "texts=${it.layout.texts.size} images=${it.layout.images.size}" }
    val ai = mirror.ai.let { "${it.phase.name} asked=${it.asked?.length ?: 0} answer=${it.answer?.length ?: 0}" }
    val widgets = mirror.widgets.takeIf { mirror.updatedAt(MirrorField.WIDGETS) != null }?.joinToString(" | ")
    return listOf(
        MirrorRow("displayActive", mirror.displayActive?.toString(), rule, age(decided?.field())),
        MirrorRow("screen", mirror.screen?.name, "ScreenTaken/ScreenReleased", age(MirrorField.SCREEN)),
        MirrorRow("ourPage", page, "ScreenTaken", age(MirrorField.OUR_PAGE)),
        MirrorRow("ai", ai, "AiPhase/AiText", age(MirrorField.AI_PHASE)),
        MirrorRow("battery", mirror.battery?.toString(), "Battery", age(MirrorField.BATTERY)),
        MirrorRow("charging", mirror.charging?.toString(), "Battery", age(MirrorField.CHARGING)),
        MirrorRow("link", mirror.link?.name, "Link", age(MirrorField.LINK)),
        MirrorRow("widgets", widgets, "WidgetsSent", age(MirrorField.WIDGETS)),
    )
}

/** The field whose stamp dates a derived display reading. */
private fun DisplaySource.field(): MirrorField =
    when (this) {
        DisplaySource.DISPLAY_FRAME -> MirrorField.DISPLAY_ON
        DisplaySource.NOT_WORN -> MirrorField.WORN
        DisplaySource.AI_WINDOW -> MirrorField.AI_PHASE
        DisplaySource.OUR_PAGE -> MirrorField.SCREEN
        DisplaySource.FOREGROUND_ENTER -> MirrorField.FOREGROUND
        DisplaySource.DASHBOARD_OPEN -> MirrorField.DASHBOARD_OPEN
    }

private const val MS_PER_S = 1000L
private const val DERIVED = "derived"
