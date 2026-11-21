// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell

import android.view.View
import android.view.WindowInsets

/**
 * M45: the app targets SDK 37, so every window is drawn edge to edge (the system no longer fits it between the bars).
 * The screen's root keeps its own padding and adds the status bar, navigation bar, display cutout and keyboard insets,
 * so no text sits under the status bar. Returns the view for `setContentView(...)`.
 */
public fun View.fitSystemBars(): View {
    val left = paddingLeft
    val top = paddingTop
    val right = paddingRight
    val bottom = paddingBottom
    val types = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
    setOnApplyWindowInsetsListener { view, insets ->
        val bars = insets.getInsets(types)
        view.setPadding(left + bars.left, top + bars.top, right + bars.right, bottom + bars.bottom)
        WindowInsets.CONSUMED
    }
    return this
}
