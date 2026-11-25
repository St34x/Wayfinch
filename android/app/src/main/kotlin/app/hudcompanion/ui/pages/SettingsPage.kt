// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import app.hudcompanion.R
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.shell.kit.KitSettingRow
import app.hudcompanion.shell.kit.KitSettingRowSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.shell.kit.SettingBinding
import app.hudcompanion.shell.kit.SettingRowForm
import app.hudcompanion.shell.kit.SettingsSection
import app.hudcompanion.ui.PageId

/**
 * PS-40 Settings, a top-level page (the bottom bar below it): the tree of the design settings sub-pages section 2,
 * frame F1. Sections Glasses (Glasses, Display, Notifications with its On / Off), Assistant
 * (Voice, then Replies: RC-3b, the value is where agent answers go, disabled while the link has no `reply.channel`),
 * Phone (Weather and units, Background)
 * and About (About with the version), chevron rows with no icon (operator 2026-11-17), each opening its own page
 * through [open]. Every control that used to sit here lives on its page now: Auto brightness on Display, the App icon
 * badge on Background, the weather rows on Weather and units, the debug entry under About > Developer tools. The
 * Assistant section holds the Voice row, which opens the I-15b Voice page (frame F4; it replaces the flat Voice row
 * I-15b put on the old root); there is no Agents row (the agent picker behind the robot button replaces that page).
 */
internal object SettingsPage {
    fun build(
        context: Context,
        style: KitStyle,
        open: (PageId) -> Unit,
    ): PageFrame =
        PageFrame(context, style, context.getString(R.string.app_settings_title)).also {
            it.addSettings(sections(context, style, settingsStore(context), open))
        }

    /** The sections of the page, as data; [replies] is the model of the Replies row (a test passes its own). */
    @Suppress("LongParameterList") // reason: the Replies model seam, the instrumented class passes its own
    internal fun sections(
        context: Context,
        style: KitStyle,
        store: SettingsStore,
        open: (PageId) -> Unit,
        replies: RepliesModel = RepliesRow.of(context),
    ): List<SettingsSection> {
        val page = { title: Int, to: PageId -> chevronRow(context, style, context.getString(title)) { open(to) } }
        return listOf(
            SettingsSection(
                listOf(
                    page(R.string.app_settings_glasses, PageId.GLASSES),
                    page(R.string.app_settings_display, PageId.DISPLAY),
                    notificationsRow(context, style, store, open),
                ),
                header = context.getString(R.string.app_settings_section_glasses),
            ),
            SettingsSection(
                listOf(page(R.string.app_settings_voice, PageId.VOICE)) + RepliesRow.build(context, style, replies),
                header = context.getString(R.string.app_settings_section_assistant),
            ),
            SettingsSection(
                listOf(
                    page(R.string.app_settings_weather_units, PageId.WEATHER_UNITS),
                    page(R.string.app_settings_background, PageId.BACKGROUND),
                ),
                header = context.getString(R.string.app_settings_section_phone),
            ),
            SettingsSection(
                listOf(aboutRow(context, style, open)),
                header = context.getString(R.string.app_settings_section_about),
            ),
        )
    }

    /** The Notifications row opens the page of NF-5; its value is `notifications.enabled`, On or Off (R17 pattern). */
    private fun notificationsRow(
        context: Context,
        style: KitStyle,
        store: SettingsStore,
        open: (PageId) -> Unit,
    ): ListRow {
        val word = { on: Boolean ->
            context.getString(if (on) R.string.app_quick_state_on else R.string.app_quick_state_off)
        }
        val form = SettingRowForm.Value(word) { open(PageId.NOTIFICATIONS) }
        val binding = SettingBinding.ofKey(store, SettingKeys.NOTIFICATIONS_ENABLED)
        val title = context.getString(R.string.app_notifications_title)
        return KitSettingRow(context, style, KitSettingRowSpec(title, binding, form))
    }

    /** The About row shows the version (R40 `Software version v 2.3.2 >`) and opens the About page. */
    private fun aboutRow(
        context: Context,
        style: KitStyle,
        open: (PageId) -> Unit,
    ): ListRow {
        val title = context.getString(R.string.app_about_title)
        val content = RowContent(title, trailing = RowTrailing.Value(versionText(context), chevron = true))
        return ListRow(context, style, content).also { it.setOnClickListener { open(PageId.ABOUT) } }
    }
}

/** The one settings store of a page (the app's private `settings` file, no log sink). */
internal fun settingsStore(context: Context): SettingsStore =
    SettingsStore(PrefsSettingsStorage(context), SettingsLog {})
