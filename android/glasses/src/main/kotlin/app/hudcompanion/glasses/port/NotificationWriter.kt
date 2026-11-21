// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.g2driver.NativeNotificationConfig
import app.hudcompanion.g2driver.sgcs.G2

/**
 * The notification calls of the vendored driver (spec notification-forwarding §4 step 5): [configure] sends the
 * `0x04` CTRL frame (and, when enabled, the whitelist-off frame) from the given config; [send] queues one phone
 * notification for the driver's file transfer (`0xC4` START, DATA, `0xC5` JSON, RESULT_CHECK). Every frame still
 * passes the installed frame gate; the outcome comes back as the driver's delivery event.
 */
internal interface NotificationWriter {
    fun configure(config: NativeNotificationConfig)

    fun send(notification: Map<String, Any>)
}

/** [NotificationWriter] on the vendored driver: its `configureNativeNotifications` and `sendPhoneNotification`. */
internal class G2NotificationWriter(
    private val g2: G2,
) : NotificationWriter {
    override fun configure(config: NativeNotificationConfig) = g2.configureNativeNotifications(config)

    override fun send(notification: Map<String, Any>) = g2.sendPhoneNotification(notification)
}
