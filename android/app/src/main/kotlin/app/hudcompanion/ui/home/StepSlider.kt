// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.widget.SeekBar
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space

/**
 * The thin slider of the Screen position page (frame 7, T1.462): the
 * platform [SeekBar] (TalkBack: a slider with its range), the filled part and the thumb in `on_surface`, the rest of
 * the track in `outline_variant`, one stop dot per value when [ticks] (Distance 3 stops, Height 13), over [range].
 */
internal fun stepSlider(
    context: Context,
    style: KitStyle,
    range: IntRange,
    ticks: Boolean,
): SeekBar =
    SeekBar(context).apply {
        min = range.first
        max = range.last
        progressTintList = ColorStateList.valueOf(style.onSurface)
        progressBackgroundTintList = ColorStateList.valueOf(style.outlineVariant)
        thumbTintList = ColorStateList.valueOf(style.onSurface)
        minimumHeight = style.px(Size.TOUCH_MIN_DP)
        if (ticks) {
            val dot = style.px(Space.Phone.XS_DP)
            tickMark =
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(style.outline)
                    setSize(dot, dot)
                }
        }
    }
