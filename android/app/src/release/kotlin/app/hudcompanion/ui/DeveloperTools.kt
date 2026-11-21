// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.content.Context
import android.view.View
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.SettingsSection

/** Release (SET-1): About has no Developer tools group and no Debug page; the debug twin builds both. */
internal object DeveloperTools {
    @Suppress("UnusedParameter", "FunctionOnlyReturningConstant") // reason: the debug twin's signature; no group here
    fun section(
        context: Context,
        style: KitStyle,
        open: (PageId) -> Unit,
    ): SettingsSection? = null

    @Suppress("UnusedParameter", "FunctionOnlyReturningConstant") // reason: the debug twin's signature; no page here
    fun page(
        context: Context,
        style: KitStyle,
        page: PageId,
        back: () -> Unit,
    ): View? = null
}
