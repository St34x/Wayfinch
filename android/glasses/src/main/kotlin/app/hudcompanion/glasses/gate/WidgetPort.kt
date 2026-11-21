// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.WidgetHooks
import app.hudcompanion.g2driver.sgcs.G2

/** The driver side of the widget experiment: its magic counter, its hub heartbeat and one send to one arm. */
internal interface WidgetPort {
    /** The driver's own `0xE0:12` heartbeat message (a copy). */
    val heartbeat: ByteArray

    fun nextMagic(): Int

    /** One frame to the left ([left]) or the right arm; the driver's `buildPackets` asks the frame gate first. */
    fun write(
        serviceId: Int,
        payload: ByteArray,
        left: Boolean,
    )
}

/**
 * [WidgetPort] on the vendored driver: the seam hunk W1 attached for [g2] in the driver's `init` block. A driver with
 * no seam throws here, at construction, after the gate and the veto are set, so nothing connects (fail closed).
 */
internal class G2WidgetPort(
    g2: G2,
) : WidgetPort {
    private val seam = checkNotNull(WidgetHooks.seam(g2)) { "the driver attached no widget seam" }

    override val heartbeat: ByteArray get() = seam.heartbeat

    override fun nextMagic(): Int = seam.nextMagic()

    override fun write(
        serviceId: Int,
        payload: ByteArray,
        left: Boolean,
    ) = seam.write(serviceId, payload, left)
}
