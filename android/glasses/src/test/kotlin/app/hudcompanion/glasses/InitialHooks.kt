// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses

import app.hudcompanion.g2driver.DriverHooks

/**
 * The driver's own `DriverHooks.gate` default, captured on the first access of this object. Every `:glasses` test that
 * assigns the gate (directly or through a `G2GlassesText`) calls [restore] before it does, so the capture is the
 * default of the fresh test JVM and a test that says "no gate installed" really runs against that default.
 */
internal object InitialHooks {
    val gate: DriverHooks.FrameGate = DriverHooks.gate

    fun restore() {
        DriverHooks.gate = gate
        DriverHooks.nativeAi = null
        DriverHooks.mic = null
        app.hudcompanion.g2driver.WidgetHooks.sink = null
    }
}
