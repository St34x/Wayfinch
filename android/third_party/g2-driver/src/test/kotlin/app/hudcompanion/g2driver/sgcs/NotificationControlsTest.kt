// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver.sgcs

import app.hudcompanion.g2driver.NativeNotificationConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The `0x04` control frames of the vendored `NotificationProto`: CTRL (cmd 1) with the passed values, then the
 * whitelist off (cmd 3 `{6: {1: 1}}`) while notifications are on; and config defaults that turn nothing on.
 */
class NotificationControlsTest {
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun controls(config: NativeNotificationConfig) =
        NotificationProto.controls(config, 0x33, 0x34).map {
            it.first to
                hex(it.second)
        }

    @Test
    fun `the defaults turn nothing on - notifications off, no pop-up, do-not-disturb on`() {
        val config = NativeNotificationConfig()
        assertEquals(false, config.enabled)
        assertEquals(false, config.autoDisplay)
        assertEquals(true, config.doNotDisturb)
        assertEquals(5, config.durationSeconds)
        assertEquals(emptyList<String>(), config.blockedApps)
    }

    @Test
    fun `on - CTRL with the passed enable, auto display, time and DND, then the whitelist off`() {
        val on = NativeNotificationConfig(enabled = true, autoDisplay = false, durationSeconds = 5, doNotDisturb = true)
        assertEquals(listOf(0x33 to "080110331a0808011000180528" + "01", 0x34 to "080310343202" + "0801"), controls(on))
        val other =
            NativeNotificationConfig(enabled = true, autoDisplay = true, durationSeconds = 10, doNotDisturb = false)
        assertEquals("080110331a080801100118" + "0a" + "2800", controls(other).first().second)
    }

    @Test
    fun `the CTRL bytes are the Even app's bytes (test_g2_offline py 154-155) plus the explicit DND 0 field`() {
        // The app's frame for enable 1, auto display 1, time 5 carries no field 5 (DND 0 is left out); Mentra's
        // builder, which we vendor, writes field 5 always: the sub-message is 2 bytes longer, the values are equal.
        val app = "080110331a06080110011805"
        val ours =
            controls(
                NativeNotificationConfig(enabled = true, autoDisplay = true, durationSeconds = 5, doNotDisturb = false),
            )
        assertEquals(app.replace("1a06", "1a08") + "2800", ours.first().second)
    }

    @Test
    fun `the whitelist frame is open-g2-hub's whitelist disable (file_service dart 140-144)`() {
        val on = NativeNotificationConfig(enabled = true)
        assertEquals("0803" + "1034" + "3202" + "0801", controls(on)[1].second)
    }

    @Test
    fun `an explicit configure off is one CTRL with enable 0 and no whitelist frame`() {
        assertEquals(listOf(0x33 to "080110331a0808001000180528" + "01"), controls(NativeNotificationConfig()))
    }
}
