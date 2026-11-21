// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import android.content.Context
import app.hudcompanion.R
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.StatusCard
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Type
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val PERCENT = 100
private const val COLUMN_MIN_DP = 156
private const val WIDEST_LEVEL = 100

/**
 * The row plan of this screen (T1.413b): the spec numbers and the texts measured with the real font at the real font
 * scale, decided once when Home is built (a font or screen change rebuilds the activity). The Home glasses tile reads
 * [QuickRowPlan.oneColumn] from here, so the row and the tile switch to one column together (round 7). The width rule
 * of the tile ([StatusCard.oneColumn]) is applied too, so the two can never disagree.
 */
internal fun quickRowPlan(
    context: Context,
    style: KitStyle,
): QuickRowPlan {
    val config = context.resources.configuration
    val contentDp = config.screenWidthDp - 2 * Space.Phone.MARGIN_DP
    val percent = (config.fontScale * PERCENT).roundToInt()
    val value = style.text(Type.Phone.TITLE_SP, Type.Phone.TITLE_LINE_SP, 0).paint
    val label = style.text(Type.Phone.LABEL_SP, Type.Phone.LABEL_LINE_SP, 0).paint
    val values =
        listOf(
            context.getString(R.string.app_quick_brightness_value, WIDEST_LEVEL),
            context.getString(R.string.app_quick_auto),
        )
    val labels =
        listOf(
            context.getString(R.string.app_quick_state_off),
            context.getString(R.string.app_quick_state_on),
            context.getString(R.string.app_quick_position_short),
        )
    val measures =
        QuickRowMeasures(
            gapPx = style.px(Space.GROUP_DP),
            insetPx = style.px(Space.Phone.SM_DP),
            // the small tile's label sits 12 from the start (the template) and 8 from the end edge
            sidesPx = style.px(Space.Phone.SM_DP) + style.px(Space.Phone.S_DP),
            iconPx = style.px(Size.Phone.ICON_DP),
            columnMinPx = style.px(COLUMN_MIN_DP),
            valueWidthPx = ceil(values.maxOf { value.measureText(it) }).toInt(),
            labelWidthPx = ceil(labels.maxOf { label.measureText(it) }).toInt(),
            titleLinePx = style.spPx(Type.Phone.TITLE_LINE_SP),
            labelLinePx = style.spPx(Type.Phone.LABEL_LINE_SP),
            innerGapPx = style.px(Space.Phone.XS_DP),
        )
    val plan = planQuickRow(style.px(contentDp), percent, measures)
    return if (StatusCard.oneColumn(contentDp, percent)) plan.copy(oneColumn = true) else plan
}
