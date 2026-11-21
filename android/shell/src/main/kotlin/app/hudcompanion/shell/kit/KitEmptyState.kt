// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout

/**
 * What an empty page says: a [title] (the heading), an optional grey [body] line and an optional [action] button. There
 * is no picture slot (the operator's rule: an empty state is words only). Give an [action] only where the page has a
 * real action of its own that the reference shows as a button; a page whose input already sits on it passes none.
 */
public data class KitEmptySpec(
    val title: CharSequence,
    val body: CharSequence? = null,
    val action: KitAction? = null,
)

/** Which optional parts of [spec] the empty state draws: the title always, the body and the button only when given. */
internal data class EmptyParts(
    val hasBody: Boolean,
    val hasAction: Boolean,
)

internal fun emptyParts(spec: KitEmptySpec): EmptyParts =
    EmptyParts(hasBody = !spec.body.isNullOrEmpty(), hasAction = spec.action != null)

/**
 * The one empty state of the app (reference screens: QuickNote, Teleprompt, Reminders): a centred heading in
 * `on_surface` (`TITLE`), a centred grey line in `muted` (`BODY`) 8 dp below it, 32 dp of room above and below, and
 * a [KitButton] 32 dp below the text only when the spec has an action. No picture, and no button without an action.
 */
public class KitEmptyState(
    context: Context,
    style: KitStyle,
    spec: KitEmptySpec,
) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val room = style.px(KitGeometry.EMPTY_ROOM_DP)
        setPadding(0, room, 0, room)
        val parts = emptyParts(spec)
        val heading =
            style.text(KitGeometry.EMPTY_TITLE_SP, KitGeometry.EMPTY_TITLE_LINE_SP, style.onSurface).apply {
                text = spec.title
                gravity = Gravity.CENTER
                isAccessibilityHeading = true
            }
        addView(heading, LayoutParams(MATCH, WRAP))
        if (parts.hasBody) {
            val line =
                style.text(KitGeometry.EMPTY_BODY_SP, KitGeometry.EMPTY_BODY_LINE_SP, style.muted).apply {
                    text = spec.body
                    gravity = Gravity.CENTER
                }
            addView(line, LayoutParams(MATCH, WRAP).apply { topMargin = style.px(KitGeometry.EMPTY_GAP_DP) })
        }
        spec.action?.let { action ->
            addView(KitButton(context, style, action), LayoutParams(MATCH, WRAP).apply { topMargin = room })
        }
    }
}
