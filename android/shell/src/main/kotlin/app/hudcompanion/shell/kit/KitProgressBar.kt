// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.content.res.ColorStateList
import android.widget.LinearLayout
import android.widget.ProgressBar

/**
 * An indeterminate linear progress bar (PS §2): 4 dp high, `accent` on `surface_variant`, full width. [PageFrame] puts
 * it directly under the app bar (y 64..68). [description] is what TalkBack says for it ("Checking the link").
 */
public class KitProgressBar(
    context: Context,
    style: KitStyle,
    description: CharSequence,
) : ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal) {
    init {
        isIndeterminate = true
        indeterminateTintList = ColorStateList.valueOf(style.accent)
        setBackgroundColor(style.surfaceVariant)
        minimumHeight = 0
        contentDescription = description
        layoutParams = LinearLayout.LayoutParams(MATCH, style.px(KitGeometry.PROGRESS_DP))
    }
}

/**
 * The same bar as a determinate share (attachments UX section 5, an upload or download): 4 dp high, `accent` on
 * [track] (`background` on his card, which is already `surface_variant`; `surface_variant` on an agent card), full
 * width; [show] sets the share. [description] is what TalkBack says for it.
 */
public class KitShareBar(
    context: Context,
    style: KitStyle,
    description: CharSequence,
    track: Int,
) : ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal) {
    init {
        isIndeterminate = false
        max = SHARE_STEPS
        progressTintList = ColorStateList.valueOf(style.accent)
        progressBackgroundTintList = ColorStateList.valueOf(track)
        minimumHeight = 0
        contentDescription = description
        layoutParams = LinearLayout.LayoutParams(MATCH, style.px(KitGeometry.PROGRESS_DP))
    }

    /** Shows [share] (0..1) of the bar filled. */
    public fun show(share: Float) {
        progress = (share.coerceIn(0f, 1f) * SHARE_STEPS).toInt()
    }

    private companion object {
        private const val SHARE_STEPS = 1000
    }
}
