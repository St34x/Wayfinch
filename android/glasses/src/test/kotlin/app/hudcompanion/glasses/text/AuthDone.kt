// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks

/**
 * T1.450 test helper: what the driver does at the end of a good connect: the READY line after the auth frames were
 * queued, then both arms' auth answers (`linkAuthenticated`), the only signal that makes the adapter CONNECTED.
 */
internal fun DriverHooks.Listener.authDone() {
    log(G2GlassesText.READY)
    linkAuthenticated()
}
