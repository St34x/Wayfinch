// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.settings.PrefsSettingsStorage

/**
 * The three phone-local settings of the message field (COMPOSER-EXPAND, R16): [maxLines] (`ui.composer_max_lines`,
 * 6, 0 = no line cap), [maxShare] (`ui.composer_max_share`, 50 percent, 0 = no share rule) and [expand]
 * (`ui.composer_expand`, on: the expand glyph and the full-screen editor). [read] is called at every layout pass, so a
 * change in the settings applies without a restart; nothing here is a number of the UI code (spec section 4).
 */
internal class ComposerLimits(
    val maxLines: Int,
    val maxShare: Int,
    val expand: Boolean,
) {
    companion object {
        /** The values now stored in [store]; the defaults while nothing is stored. */
        fun read(store: SettingsStore): ComposerLimits =
            ComposerLimits(
                store.get(SettingKeys.UI_COMPOSER_MAX_LINES),
                store.get(SettingKeys.UI_COMPOSER_MAX_SHARE),
                store.get(SettingKeys.UI_COMPOSER_EXPAND),
            )

        /** The store of the app's own preferences, to read from at each pass ([read]). */
        fun store(context: Context): SettingsStore = SettingsStore(PrefsSettingsStorage(context), SettingsLog {})
    }
}
