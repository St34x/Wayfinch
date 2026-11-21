// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.core.settings.SetOutcome
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore

/** What the Notifications page shows: the six `notifications.*` settings it owns, read from the store. */
internal data class NotificationsState(
    val master: Boolean,
    val autoDisplay: Boolean,
    val dnd: Boolean,
    val maskCodes: Boolean,
    val displayTimeS: Int,
    val apps: Set<String>,
)

/** A launcher app of the Apps card: its package (the allowlist entry) and the label the row shows. */
internal data class LauncherApp(
    val packageName: String,
    val label: String,
)

/**
 * The Notifications page's model (spec notification-forwarding section 2): reads and writes only the keys NF-3 defines
 * in [SettingKeys] and nothing else. It never touches the glasses link: the wiring that reacts to a changed setting is
 * NF-4's. A switch the store did not take as given reads back as it was.
 */
internal class NotificationsModel(
    private val store: SettingsStore,
) {
    fun state(): NotificationsState =
        NotificationsState(
            master = store.get(SettingKeys.NOTIFICATIONS_ENABLED),
            autoDisplay = store.get(SettingKeys.NOTIFICATION_AUTO_DISPLAY),
            dnd = store.get(SettingKeys.NOTIFICATION_DND),
            maskCodes = store.get(SettingKeys.NOTIFICATION_MASK_CODES),
            displayTimeS = store.get(SettingKeys.NOTIFICATION_DISPLAY_TIME_S),
            apps = store.get(SettingKeys.NOTIFICATION_APPS).toSet(),
        )

    fun setMaster(on: Boolean) {
        store.set(SettingKeys.NOTIFICATIONS_ENABLED, on)
    }

    fun setAutoDisplay(on: Boolean) {
        store.set(SettingKeys.NOTIFICATION_AUTO_DISPLAY, on)
    }

    fun setDnd(on: Boolean) {
        store.set(SettingKeys.NOTIFICATION_DND, on)
    }

    fun setMaskCodes(on: Boolean) {
        store.set(SettingKeys.NOTIFICATION_MASK_CODES, on)
    }

    /** Stores [seconds] when it is one of [DISPLAY_TIMES_S]; false (nothing written) for any other value. */
    fun setDisplayTime(seconds: Int): Boolean {
        if (seconds !in DISPLAY_TIMES_S) return false
        return store.set(SettingKeys.NOTIFICATION_DISPLAY_TIME_S, seconds) == SetOutcome.STORED
    }

    /**
     * Switches [packageName] on or off in the allowlist, keeping every other entry in its place. False when the store
     * did not take the list as given (a package name its grammar refuses): the list before is written back.
     */
    fun setApp(
        packageName: String,
        on: Boolean,
    ): Boolean {
        val before = store.get(SettingKeys.NOTIFICATION_APPS)
        val next = if (on) (before + packageName).distinct() else before - packageName
        if (store.set(SettingKeys.NOTIFICATION_APPS, next) == SetOutcome.STORED) return true
        store.set(SettingKeys.NOTIFICATION_APPS, before)
        return false
    }
}

/** The values of the Display time sheet, the ones the setting takes (3, 5 or 10 seconds). */
internal val DISPLAY_TIMES_S: List<Int> = listOf(SHORT_TIME_S, DEFAULT_TIME_S, LONG_TIME_S)

private const val SHORT_TIME_S = 3
private const val DEFAULT_TIME_S = 5
private const val LONG_TIME_S = 10

/** The rows of the Apps card: [found] without [own] and without a package twice, sorted by label, case ignored. */
internal fun appsForList(
    found: List<LauncherApp>,
    own: String,
): List<LauncherApp> =
    found
        .filter { it.packageName != own }
        .distinctBy { it.packageName }
        .sortedWith(
            compareBy<LauncherApp, String>(String.CASE_INSENSITIVE_ORDER) { it.label }.thenBy { it.packageName },
        )

/** Turning the master on first shows the ask when Android has not yet given the app notification access. */
internal fun needsAccessAsk(
    turningOn: Boolean,
    granted: Boolean,
): Boolean = turningOn && !granted

/** The master as it really is once Android's notification-access screen was left: on only while access is given. */
internal fun masterAfterAccess(
    master: Boolean,
    granted: Boolean,
): Boolean = master && granted

/** The row of [seconds] in the Display time sheet, or null when it is not one of [DISPLAY_TIMES_S]. */
internal fun displayTimeSelected(seconds: Int): Int? = DISPLAY_TIMES_S.indexOf(seconds).takeIf { it >= 0 }
