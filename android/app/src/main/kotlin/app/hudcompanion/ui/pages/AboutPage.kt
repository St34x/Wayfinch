// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import app.hudcompanion.R
import app.hudcompanion.shell.kit.KitSettingRow
import app.hudcompanion.shell.kit.KitSettingRowSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.shell.kit.SettingRowForm
import app.hudcompanion.shell.kit.SettingsSection
import app.hudcompanion.ui.DeveloperTools
import app.hudcompanion.ui.PageId

/**
 * PS-43 Settings > About, a sub-page (back button, no bottom bar; frame F8 of the design settings sub-pages, R40
 * `About`): the Software version (read-only: a value, no chevron, not a target), the Weather data credit
 * (WEATHER-PHONE:
 * Open-Meteo, CC BY 4.0, a tap opens open-meteo.com in the browser) and, in debug and prototype builds only, the group
 * Developer tools ([DeveloperTools]: Export log, Debug).
 */
internal object AboutPage {
    fun build(
        context: Context,
        style: KitStyle,
        onBack: () -> Unit,
        open: (PageId) -> Unit,
    ): PageFrame =
        PageFrame(context, style, context.getString(R.string.app_about_title), onBack).also {
            it.addSettings(sections(context, style, open))
        }

    /** The sections of the page, as data. */
    internal fun sections(
        context: Context,
        style: KitStyle,
        open: (PageId) -> Unit,
    ): List<SettingsSection> =
        listOfNotNull(
            SettingsSection(listOf(versionRow(context, style), weatherRow(context, style))),
            DeveloperTools.section(context, style, open),
        )

    private fun versionRow(
        context: Context,
        style: KitStyle,
    ): ListRow {
        val spec =
            KitSettingRowSpec(
                context.getString(R.string.app_about_version),
                fixedBinding(versionText(context)),
                SettingRowForm.Value<String>({ it }),
            )
        return KitSettingRow(context, style, spec)
    }

    private fun weatherRow(
        context: Context,
        style: KitStyle,
    ): ListRow {
        val value = RowTrailing.Value(context.getString(R.string.app_about_weather_value), chevron = true)
        val content =
            RowContent(
                context.getString(R.string.app_about_weather_title),
                context.getString(R.string.app_about_weather_licence),
                trailing = value,
            )
        val row = ListRow(context, style, content)
        row.setOnClickListener {
            val link = Intent(Intent.ACTION_VIEW, Uri.parse(context.getString(R.string.app_about_weather_url)))
            try {
                context.startActivity(link)
            } catch (_: ActivityNotFoundException) {
                // no browser on the phone: the row stays, nothing opens
            }
        }
        return row
    }
}

/** The installed build's version as the Settings About row and the About page show it: `1.0 (5336)`. */
internal fun versionText(context: Context): String {
    val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
    return context.getString(R.string.app_about_version_value, info.versionName.orEmpty(), info.longVersionCode)
}
