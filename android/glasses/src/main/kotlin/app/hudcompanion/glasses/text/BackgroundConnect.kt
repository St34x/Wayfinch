// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks

/**
 * Spec B-34: whether the next connect of the glasses is a background connect (`connectGatt` with `autoConnect = true`
 * on the LE transport, both arms by their stored addresses, no scan) instead of a direct one. The app's reconnect
 * policy raises it for its "waiting for glasses" attempts and lowers it for every other attempt; the adapter's GATT
 * step of a background connect has no time limit. One process-wide value, the driver's [DriverHooks.autoConnect].
 */
public object BackgroundConnect {
    public var on: Boolean
        get() = DriverHooks.autoConnect
        set(value) {
            DriverHooks.autoConnect = value
        }
}
