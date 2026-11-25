// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore

/**
 * The first step on every path that hands us a notification (spec notification-forwarding §4 step 2), before any
 * text is read. In this order: the master switch, the apps he switched on one by one (none by default), a package
 * name over the firmware's 63-byte `app_identifier` cap (never sent, Lead steer 2026-11-15), group
 * summaries, our own app, local-only, secret visibility, ongoing and foreground-service unless
 * `notifications.include_ongoing`. No chat or sender check: every notification of an enabled app is shown read-only.
 * Our own app is a source on its [ownChannels] only (operator 2026-11-21: the agent replies channel), enabled by
 * default, under the same master switch and the same skips; every other notification of ours is dropped as `own`.
 * The settings are read at each call. Pure apart from the store read.
 */
internal class NotificationFilter(
    private val settings: SettingsStore,
    private val ownPackage: String,
    private val ownChannels: Set<String> = emptySet(),
) {
    /** The reason [meta] is not sent, or null when it passes. */
    fun drop(meta: NotificationMeta): DropReason? =
        when {
            !settings.get(SettingKeys.NOTIFICATIONS_ENABLED) -> DropReason.MASTER_OFF
            !ownSource(meta) && meta.packageName !in settings.get(SettingKeys.NOTIFICATION_APPS) -> DropReason.APP_OFF
            meta.packageName.toByteArray(Charsets.UTF_8).size > APP_ID_CAP -> DropReason.PACKAGE_TOO_LONG
            else -> skip(meta)
        }

    /** The skips after the master, the allowlist and the package cap, in the spec order. */
    private fun skip(meta: NotificationMeta): DropReason? =
        when {
            meta.summary -> DropReason.SUMMARY
            meta.packageName == ownPackage && !ownSource(meta) -> DropReason.OWN
            meta.localOnly -> DropReason.LOCAL_ONLY
            meta.secret -> DropReason.SECRET
            meta.ongoing && !settings.get(SettingKeys.NOTIFICATION_INCLUDE_ONGOING) -> DropReason.ONGOING
            else -> null
        }

    /** A post of our own app on one of its source channels. */
    private fun ownSource(meta: NotificationMeta): Boolean =
        meta.packageName == ownPackage && meta.channel != null && meta.channel in ownChannels
}

/** The firmware cap of `app_identifier` in UTF-8 bytes (limits.dart; the driver cuts the other fields). */
private const val APP_ID_CAP = 63
