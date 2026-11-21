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
