// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import app.hudcompanion.R
import app.hudcompanion.shell.kit.KitSheet
import app.hudcompanion.shell.kit.KitSheetChoices
import app.hudcompanion.shell.kit.KitSheetSpec
import app.hudcompanion.shell.kit.KitStyle

/**
 * The Display time chooser (spec notification-forwarding section 2, operator 2026-11-15): the kit's bottom sheet with
 * one row per value of [DISPLAY_TIMES_S] and the row of [current] marked. A tap on a row calls [onPick] with its
 * seconds and closes the sheet; Back and a tap on the scrim close it and change nothing. All of the sheet's look and
 * behaviour is [KitSheet] (its [KitSheetChoices] form); this is only the data.
 */
internal fun displayTimeSheet(
    context: Context,
    style: KitStyle,
    current: Int,
    onPick: (Int) -> Unit,
): KitSheet =
    KitSheet(
        context,
        style,
        KitSheetSpec(
            title = context.getString(R.string.app_notifications_display_time),
            choices =
                KitSheetChoices(
                    labels = DISPLAY_TIMES_S.map { context.getString(R.string.app_notifications_seconds, it) },
                    selected = displayTimeSelected(current),
                    onPick = { onPick(DISPLAY_TIMES_S[it]) },
                ),
        ),
    )
