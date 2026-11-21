// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import app.hudcompanion.R
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame

/** PS-22 Plugins, a top-level page (the bottom bar below it); empty until T1.415 fills it. */
internal object PluginsPage {
    fun build(
        context: Context,
        style: KitStyle,
    ): PageFrame = PageFrame(context, style, context.getString(R.string.app_plugins_title))
}
