// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import app.hudcompanion.R
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame

/** PS-41 Settings > Link, a sub-page (back button, no bottom bar); empty until T1.385a fills it. */
internal object LinkPage {
    fun build(
        context: Context,
        style: KitStyle,
        onBack: () -> Unit,
    ): PageFrame = PageFrame(context, style, context.getString(R.string.app_link_title), onBack)
}
