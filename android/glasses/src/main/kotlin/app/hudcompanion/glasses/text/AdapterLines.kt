// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

/**
 * Log lines of [G2GlassesText] that no test names through the adapter (no address, no payload bytes), split out of
 * `G2GlassesText.kt` for the 400-line file limit when the widget, Even AI and settings rows met there.
 */
internal object AdapterLines {
    /** The gate's one line for a frame after a failed pin write: denied whatever its row (no payload bytes). */
    const val GATE_CLOSED = "DENY pin not stored"

    /** T1.450: the connect found the phone's Bluetooth off (ERROR at once, the policy retries). */
    const val BLUETOOTH_OFF = "glasses: bluetooth off"

    /** T1.450: no auth answer of both arms after the 6 s soft wait; the link goes on (spec B-09). */
    const val AUTH_UNACKED = "glasses: auth unacked, going on"
}
