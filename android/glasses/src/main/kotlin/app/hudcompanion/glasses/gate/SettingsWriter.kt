// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.sgcs.G2

/**
 * The display-settings writes of the driver (T1.462): each call builds its `0x09:1` frames in the driver, and every
 * frame still passes the installed frame gate ([SettingsRow] admits one setting per frame), so a denied one builds no
 * packet. Values are the firmware's own (the caller maps the phone's slider).
 */
internal interface SettingsWriter {
    /** Manual brightness: the auto-0 frame, then the [level] frame. */
    fun setBrightness(level: Int)

    /** The auto brightness frame alone: [on] or off (the glasses keep their level). */
    fun setAutoBrightness(on: Boolean)

    /** The firmware's silent mode `{6: {1: on}}`. */
    fun setSilent(on: Boolean)

    /** The height frame, then the distance frame. */
    fun setPosition(
        height: Int,
        distance: Int,
    )

    /** The head-up switch frame `{4: {1: on}}` alone, then one settings read to verify (HEADUP-DRV). */
    fun setHeadUp(on: Boolean)

    /** The driver's head-up angle write: switch on, then `{4: {2: degrees}}`, then one settings read to verify. */
    fun setHeadUpAngle(degrees: Int)

    /** NOTIF-COUNT: one settings read alone (`0x09:2`, the driver's basic read); its reply carries every value. */
    fun read()
}

/**
 * [SettingsWriter] on the vendored driver: its `setBrightness`, `setSilentMode`, `setDashboardPosition`,
 * `setHeadUpSwitch` and `setHeadUpAngle`; the head-up writes are followed by `requestVersionInfo` (the driver's
 * settings read `0x09:2`), whose reply carries the head-up tags; [read] is that read alone (NOTIF-COUNT).
 */
internal class G2SettingsWriter(
    private val g2: G2,
) : SettingsWriter {
    override fun setBrightness(level: Int) = g2.setBrightness(level, false)

    override fun setAutoBrightness(on: Boolean) = g2.setBrightness(AUTO_ONLY, on)

    override fun setSilent(on: Boolean) = g2.setSilentMode(on)

    override fun setPosition(
        height: Int,
        distance: Int,
    ) = g2.setDashboardPosition(height, distance)

    override fun setHeadUp(on: Boolean) {
        g2.setHeadUpSwitch(on)
        g2.requestVersionInfo()
    }

    override fun setHeadUpAngle(degrees: Int) {
        g2.setHeadUpAngle(degrees)
        g2.requestVersionInfo()
    }

    override fun read() = g2.requestVersionInfo()

    private companion object {
        /** A negative level makes the driver send the auto frame only (hunk H13). */
        private const val AUTO_ONLY = -1
    }
}
