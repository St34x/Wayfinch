// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.app.Dialog
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.provider.Settings
import android.view.ViewTreeObserver
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import app.hudcompanion.R
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.notifications.PhoneNotificationListener
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitSheet
import app.hudcompanion.shell.kit.KitSheetSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.shell.kit.RowTrailing.Switch as RowSwitch

/**
 * Settings -> Notifications (spec notification-forwarding section 2; reference R35 `even-app-notifications`): the
 * switch, the Display card (Auto display, Don't disturb other features, Display time, Hide codes) and the Apps card
 * with one switch per launcher app, all off until he switches one on. The page reads and writes the `notifications.*`
 * settings through [NotificationsModel] and nothing else: it never touches the glasses link and shows no notification
 * content. Turning the master on while Android has not given the app notification access first shows the ask with the
 * threat-model line, then the system's notification-access screen.
 */
internal object NotificationsPage {
    fun build(
        context: Context,
        style: KitStyle,
        back: () -> Unit,
    ): PageFrame {
        val model = NotificationsModel(SettingsStore(PrefsSettingsStorage(context), SettingsLog {}))
        return NotificationsScreen(context, style, model, back).frame
    }
}

private class NotificationsScreen(
    private val context: Context,
    private val style: KitStyle,
    private val model: NotificationsModel,
    back: () -> Unit,
) {
    val frame = PageFrame(context, style, context.getString(R.string.app_notifications_title), back)
    private val display = Card(context, style)
    private val master = masterRow()
    private var dialog: Dialog? = null
    private var awaitingAccess = false // the system's notification-access screen was opened and not yet left
    private var leftForAccess = false // ... and our window has lost focus to it
    private val focus = ViewTreeObserver.OnWindowFocusChangeListener { backFromAccess(it) }

    init {
        frame.addBlock(Card(context, style).also { it.addRow(master) })
        frame.addSection(context.getString(R.string.app_notifications_display))
        fillDisplay()
        frame.addBlock(display)
        val apps = appsForList(launcherApps(context), context.packageName)
        if (apps.isNotEmpty()) {
            frame.addSection(context.getString(R.string.app_notifications_apps))
            frame.addBlock(appsCard(apps))
        }
        frame.doOnAttach { frame.viewTreeObserver.addOnWindowFocusChangeListener(focus) }
        frame.doOnDetach {
            frame.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
            closeDialog() // a dialog never outlives its page
        }
    }

    private fun switchRow(
        title: Int,
        on: Boolean,
        change: (Boolean) -> Unit,
    ): ListRow =
        toggleRow(context, style, context.getString(title)).also {
            it.checked = on
            it.onChange = change
        }

    private fun masterRow(): ListRow {
        val row = toggleRow(context, style, context.getString(R.string.app_notifications_title))
        row.checked = model.state().master
        row.onChange = { on -> masterTapped(row, on) }
        return row
    }

    private fun masterTapped(
        row: ListRow,
        on: Boolean,
    ) {
        if (!needsAccessAsk(on, accessGranted(context))) {
            model.setMaster(on)
            return
        }
        row.checked = false // the master turns on only after he agreed to the ask
        val spec =
            KitSheetSpec(
                title = context.getString(R.string.app_notifications_title),
                body = context.getString(R.string.app_notifications_ask_body),
                dismiss = KitAction(KitButtonSpec(context.getString(R.string.app_dialog_cancel))) { closeDialog() },
                confirm =
                    KitAction(KitButtonSpec(context.getString(R.string.app_glasses_battery_ok))) {
                        closeDialog()
                        model.setMaster(true)
                        row.checked = true
                        openAccessScreen()
                    },
            )
        dialog = KitSheet(context, style, spec).also { it.show() }
    }

    /**
     * Our window got or lost focus. After the system's access screen opened, the first focus back is his return from
     * it: the master then shows what is true, off unless Android gave the access, and stays off.
     */
    private fun backFromAccess(hasFocus: Boolean) {
        if (!awaitingAccess) return
        if (!hasFocus) {
            leftForAccess = true
        } else if (leftForAccess) {
            awaitingAccess = false
            leftForAccess = false
            settleMaster()
        }
    }

    /** The master switch and its setting show what is true: on only while Android gives the notification access. */
    private fun settleMaster() {
        if (masterAfterAccess(model.state().master, accessGranted(context))) return
        model.setMaster(false)
        master.checked = false
    }

    /** The Display card from the stored values; run again after the Display time changes, to show its new value. */
    private fun fillDisplay() {
        val state = model.state()
        display.removeAllViews()
        // No row of this card or of the master card has a glyph until the set draws bell, display and clock (DS-09):
        // the icons of a card are all or none, so the text of every row starts at the same x.
        display.addRow(switchRow(R.string.app_notifications_auto_display, state.autoDisplay, model::setAutoDisplay))
        display.addRow(switchRow(R.string.app_notifications_dnd, state.dnd, model::setDnd))
        val title = context.getString(R.string.app_notifications_display_time)
        val time = context.getString(R.string.app_notifications_seconds, state.displayTimeS)
        val row = ListRow(context, style, RowContent(title, trailing = RowTrailing.Value(time, chevron = true)))
        row.setOnClickListener { openTimeSheet() }
        display.addRow(row)
        display.addRow(switchRow(R.string.app_notifications_hide_codes, state.maskCodes, model::setMaskCodes))
    }

    private fun openTimeSheet() {
        dialog =
            displayTimeSheet(context, style, model.state().displayTimeS) { seconds ->
                dialog = null
                if (model.setDisplayTime(seconds)) fillDisplay()
            }.also { it.show() }
    }

    private fun appsCard(apps: List<LauncherApp>): Card {
        val on = model.state().apps
        val card = Card(context, style)
        for (app in apps) {
            val row = toggleRow(context, style, app.label, icon = appIcon(context, app.packageName))
            row.checked = app.packageName in on
            row.onChange = { now -> if (!model.setApp(app.packageName, now)) row.checked = !now }
            card.addRow(row)
        }
        return card
    }

    private fun closeDialog() {
        dialog?.dismiss()
        dialog = null
    }

    private fun openAccessScreen() {
        try {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            awaitingAccess = true
        } catch (_: ActivityNotFoundException) {
            settleMaster() // a phone without the screen can never give the access: the master is off
        }
    }
}

private fun accessGranted(context: Context): Boolean =
    context
        .getSystemService(NotificationManager::class.java)
        .isNotificationListenerAccessGranted(ComponentName(context, PhoneNotificationListener.NAME))

/** A kit list row with the switch trailing (DS-12) and an optional leading [icon]. */
private fun toggleRow(
    context: Context,
    style: KitStyle,
    title: CharSequence,
    icon: Drawable? = null,
): ListRow = ListRow(context, style, RowContent(title, icon = icon, trailing = RowSwitch()))

/** The launcher apps (the manifest's `queries` holds the MAIN / LAUNCHER intent only). */
private fun launcherApps(context: Context): List<LauncherApp> {
    val packages = context.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return packages
        .queryIntentActivities(launcher, PackageManager.ResolveInfoFlags.of(0))
        .map { LauncherApp(it.activityInfo.packageName, it.loadLabel(packages).toString()) }
}

/** The app's launcher icon from the package manager, held in memory for the row only; none when it has none. */
private fun appIcon(
    context: Context,
    packageName: String,
): Drawable? =
    try {
        context.packageManager.getApplicationIcon(packageName)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }
