// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.content.Context
import android.content.Intent
import android.view.View
import app.hudcompanion.R
import app.hudcompanion.debug.AboutActivity
import app.hudcompanion.debug.LinkSettingsActivity
import app.hudcompanion.debug.shareLogBundle
import app.hudcompanion.glasses.gate.WidgetEntries
import app.hudcompanion.service.GlassesOwner
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.SettingsSection
import app.hudcompanion.ui.pages.chevronRow

/**
 * Debug and prototype builds only (T1.383a review B2, SET-1 operator 2026-11-17): the group `Developer tools` at the
 * end of Settings > About, Export log first (the log bundle through the share sheet) and Debug second (the page of the
 * old debug entry: Link settings, About this build and Re-add test widget). The Prototype row and the flat Debug
 * section of the Settings tab are gone. The release twin adds nothing. WIDGET-HIDE-EMPTY: the `Re-add test widget` row
 * puts the widget test entry back into the app's entry list (the widget run sends it again), so the operator can
 * repeat his tick test.
 */
internal object DeveloperTools {
    /** The old screens the Debug page opens, in their order on it. */
    val SCREENS: List<Pair<Int, Class<*>>> =
        listOf(
            R.string.app_settings_debug_link to LinkSettingsActivity::class.java,
            R.string.app_settings_debug_about to AboutActivity::class.java,
        )

    /** The About page's group: Export log, then Debug (which opens [PageId.DEBUG] through [open]). */
    fun section(
        context: Context,
        style: KitStyle,
        open: (PageId) -> Unit,
    ): SettingsSection? {
        val export =
            chevronRow(context, style, context.getString(R.string.app_about_export_log)) {
                shareLogBundle(context)
            }
        val debug =
            chevronRow(context, style, context.getString(R.string.app_settings_debug_section)) {
                open(PageId.DEBUG)
            }
        return SettingsSection(listOf(export, debug), header = context.getString(R.string.app_about_dev))
    }

    /** The page behind [PageId.DEBUG]; null for any other page (the shell builds those itself). */
    fun page(
        context: Context,
        style: KitStyle,
        page: PageId,
        back: () -> Unit,
    ): View? {
        if (page != PageId.DEBUG) return null
        val screens =
            SCREENS.map { (title, screen) ->
                chevronRow(context, style, context.getString(title)) { context.startActivity(Intent(context, screen)) }
            }
        val frame = PageFrame(context, style, context.getString(R.string.app_settings_debug_section), back)
        frame.addSettings(listOf(SettingsSection(screens + readdWidgetRow(context, style))))
        return frame
    }

    private fun readdWidgetRow(
        context: Context,
        style: KitStyle,
    ): ListRow {
        val title = context.getString(R.string.app_settings_debug_readd_widget)
        return ListRow(context, style, RowContent(title)).also {
            it.setOnClickListener { GlassesOwner.widgetEntries.add(WidgetEntries.TEST) }
        }
    }
}
