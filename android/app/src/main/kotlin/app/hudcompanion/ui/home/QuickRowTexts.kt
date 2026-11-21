// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import android.content.Context
import android.graphics.drawable.Drawable
import app.hudcompanion.R
import app.hudcompanion.shell.kit.KitQuickTileKind
import app.hudcompanion.shell.kit.KitQuickTileSpec
import app.hudcompanion.shell.kit.KitSliderTexts

/** The Brightness slider's texts (TalkBack name and state, the visible value, Auto), all from the resources. */
internal fun quickSliderTexts(context: Context) =
    KitSliderTexts(
        name = context.getString(R.string.app_quick_brightness),
        value = { context.getString(R.string.app_quick_brightness_value, it) },
        state = { context.getString(R.string.app_quick_brightness_state, it) },
        auto = context.getString(R.string.app_quick_auto),
        autoOff = context.getString(R.string.app_quick_brightness_auto_off),
    )

/** Silent mode: a switch with the visible line Off / On and the full name for TalkBack and the tooltip. */
internal fun quickSilentSpec(
    context: Context,
    icon: Drawable,
) = KitQuickTileSpec(
    kind = KitQuickTileKind.SWITCH,
    name = context.getString(R.string.app_quick_silent),
    label = { context.getString(if (it) R.string.app_quick_state_on else R.string.app_quick_state_off) },
    icon = icon,
)

/** Screen position: a button with the short visible word, the full name and the click label "open". */
internal fun quickPositionSpec(
    context: Context,
    icon: Drawable,
) = KitQuickTileSpec(
    kind = KitQuickTileKind.BUTTON,
    name = context.getString(R.string.app_quick_position),
    label = { context.getString(R.string.app_quick_position_short) },
    icon = icon,
    clickLabel = context.getString(R.string.app_quick_action_open),
)
