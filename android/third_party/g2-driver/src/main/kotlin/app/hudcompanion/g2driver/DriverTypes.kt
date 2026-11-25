// SPDX-License-Identifier: Apache-2.0
// Host shim, not upstream code (see UPSTREAM.md, "Host shims").
package app.hudcompanion.g2driver

/** Camera request type named in a driver signature; the G2 has no camera and never reads it. */
class PhotoRequest

/**
 * The firmware notification controls (`0x04` CTRL). The defaults turn nothing on: notifications off, no pop-up (auto
 * display off), do-not-disturb on; the app builds every value it sends from its own settings.
 */
data class NativeNotificationConfig(
    val enabled: Boolean = false,
    val autoDisplay: Boolean = false,
    val durationSeconds: Int = 5,
    val doNotDisturb: Boolean = true,
    val blockedApps: List<String> = emptyList(),
)

data class NativeNotificationStatus(
    val supported: Boolean = false,
    val source: String = "unsupported",
    val authorization: String = "unknown",
    val state: String = "unavailable",
    val config: NativeNotificationConfig = NativeNotificationConfig(),
    val error: String = "",
) {
    fun toMap(): Map<String, Any> = mapOf("supported" to supported, "state" to state, "error" to error)
}

/**
 * The display settings the glasses reported (T1.462): from the settings read reply (`0x09` cmd 2, field 4: tag 2
 * brightness level, 18 auto brightness, 3 height, 4 distance, 14 silent mode, 7 head-up switch [headUp], 8 head-up
 * angle [headUpAngle] in degrees, 19 the glasses' own unread notification count [unread], NOTIF-COUNT) or the silent
 * push (`0x09` cmd 3, field 5.2: [silent] only). Null = not in that reply (for the head-up pair and the count: unknown,
 * see `Bridge.settingsOf`); raw values, the app maps them.
 */
data class DeviceSettings(
    val level: Int? = null,
    val auto: Boolean? = null,
    val height: Int? = null,
    val distance: Int? = null,
    val silent: Boolean? = null,
    val headUp: Boolean? = null,
    val headUpAngle: Int? = null,
    val unread: Int? = null,
)
