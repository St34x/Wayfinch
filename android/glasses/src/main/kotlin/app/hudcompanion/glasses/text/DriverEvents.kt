// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.glasses.port.CaseInfo
import app.hudcompanion.glasses.port.GlassesSettings

/**
 * What the glasses port (`port/G2GlassesPort`) takes from the driver's single listener, which [G2GlassesText] owns.
 * Every call comes from the driver's typed callbacks or the gate, never from a driver log line, and only while the
 * adapter owns the hooks.
 */
internal interface DriverEvents {
    /** The raw battery value the driver reported (may be out of range; the port maps it). */
    fun battery(
        level: Int,
        charging: Boolean,
    )

    /** One touch event: the driver's gesture name and its source (null stays null). */
    fun touch(
        gesture: String,
        source: Int?,
    )

    /**
     * One typed sys event the driver maps to no gesture (hold 9, release 10, ...): raw type and source. Returns the
     * one fixed, content-free line the adapter logs for a dropped hold, or null.
     */
    fun sysEvent(
        type: Int,
        source: Int?,
    ): String?

    /** A frame the gate let through: its service id and field-1 command (-1 when none), after its decision line. */
    fun frameAllowed(
        serviceId: Int,
        command: Int,
    )

    /** The text path (`showText`, `clear`) ran: it replaces the driver's page, so a declared page is gone. */
    fun textPathUsed()

    /** T1.462: the display settings of a read reply or a silent push (null = not in that message). */
    fun deviceSettings(settings: GlassesSettings) {}

    /** NOTIF-COUNT: the glasses took one notification (delivery status `delivered`): their unread count changed. */
    fun notificationDelivered() {}

    /** A caseInfo the glasses sent on `0x81` ([CaseInfo]), decoded from the driver's raw payload. */
    fun caseInfo(info: CaseInfo)
}
