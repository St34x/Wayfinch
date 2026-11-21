// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import androidx.core.view.doOnDetach
import app.hudcompanion.R
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.service.LinkChannel
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.SettingBinding
import app.hudcompanion.shell.kit.SettingsSection

/**
 * Settings > Background, a sub-page (frame F7 of the design settings sub-pages, R38 `Background tasks`: rows with a
 * description line). The App icon badge switch (`notifications.app_icon_badge`, moved from the Settings root: the
 * write also moves the running link notification to the matching channel) with its line, then under Link the Connect
 * attempt limit value row (`link.connecting_limit_s`, a sheet with No limit and its stops) with its line.
 */
internal object BackgroundPage {
    /** `link.connecting_limit_s`: how long one direct connect attempt may take, in seconds; 0 = no limit. */
    internal val CONNECT_LIMIT =
        NumberSetting(
            SettingKeys.LINK_CONNECTING_LIMIT_S,
            R.string.app_link_limit,
            NumberStops.CONNECT_LIMIT_S,
            ::seconds,
        )

    private fun seconds(
        context: Context,
        count: Int,
    ): CharSequence =
        if (count == 0) {
            context.getString(R.string.app_link_limit_none)
        } else {
            context.getString(R.string.app_seconds, count)
        }

    fun build(
        context: Context,
        style: KitStyle,
        back: () -> Unit,
    ): PageFrame {
        val sheet = OpenSheet()
        val frame = PageFrame(context, style, context.getString(R.string.app_settings_background), back)
        frame.addSettings(sections(context, style, settingsStore(context), sheet))
        frame.doOnDetach { sheet.close() } // a sheet never outlives its page
        return frame
    }

    /** The sections of the page, as data. */
    internal fun sections(
        context: Context,
        style: KitStyle,
        store: SettingsStore,
        sheet: OpenSheet,
    ): List<SettingsSection> {
        val badge =
            SettingBinding
                .ofKey(store, SettingKeys.APP_ICON_BADGE)
                .afterWrite { LinkChannel.badgeChanged(context) }
        return listOf(
            SettingsSection(
                listOf(switchRow(context, style, context.getString(R.string.app_settings_app_icon_badge), badge)),
                footer = context.getString(R.string.app_background_badge_hint),
            ),
            SettingsSection(
                listOf(numberRow(context, style, CONNECT_LIMIT, sheet)),
                header = context.getString(R.string.app_link_title),
                footer = context.getString(R.string.app_link_limit_hint),
            ),
        )
    }
}
