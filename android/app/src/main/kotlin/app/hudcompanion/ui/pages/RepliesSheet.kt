// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import app.hudcompanion.R
import app.hudcompanion.shell.kit.KitSheet
import app.hudcompanion.shell.kit.KitSheetChoices
import app.hudcompanion.shell.kit.KitSheetSpec
import app.hudcompanion.shell.kit.KitStyle

/**
 * The Replies chooser (spec reply-channel section 6): the kit's bottom sheet with one row per entry of
 * [RepliesModel.choices] (`App` first, then the server's channels in its order) and the row of
 * [RepliesModel.selected] marked. A tap on a row calls [RepliesModel.pick] and closes the sheet; Back and a tap on the
 * scrim close it and change nothing. All of the sheet's look and behaviour is [KitSheet] (its [KitSheetChoices] form,
 * as in [displayTimeSheet]); this is only the data.
 */
internal fun repliesSheet(
    context: Context,
    style: KitStyle,
    model: RepliesModel,
): KitSheet {
    val choices = model.choices()
    return KitSheet(
        context,
        style,
        KitSheetSpec(
            title = context.getString(R.string.app_replies_title),
            choices =
                KitSheetChoices(
                    labels = choices.map { it.label },
                    selected = model.selected(),
                    onPick = { model.pick(choices[it].platform) },
                ),
        ),
    )
}
