// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.glasses.port.GlassesSettings

/** The angle `Reset to default` sends (operator 2026-11-17). */
private const val RESET_DEGREES = 30

/**
 * The HeadUp display page (frame F3 of the settings sub-pages design): the head-up switch and angle as the glasses
 * [reported] them (read tags 7 and 8), and the page's writes. The switch is usable once the glasses reported it. The
 * fan and `Reset to default` are usable only while the glasses report the switch ON and an angle, because an angle
 * write is the driver's own: the switch-on frame first, then the angle, and an OFF must stay OFF. Turning the switch
 * off writes the switch frame alone; the angle stays on the glasses. A write the gate let through shows until the
 * glasses' read reply that follows it ([GlassesControls.follow]); a refused one leaves what they reported, so the
 * page puts its control back on that (the Screen position page's rule).
 */
internal class HeadUpModel(
    private val reported: () -> GlassesSettings = { GlassesControls.state },
    private val switchWriter: (Boolean) -> Boolean = GlassesControls::setHeadUp,
    private val angleWriter: (Int) -> Boolean = GlassesControls::setHeadUpAngle,
) {
    /** The switch as the glasses reported it; null while they have not (the row is disabled then). */
    fun switchState(): Boolean? = reported().headUp

    /** The angle in degrees as the glasses reported it; null while they have not. */
    fun angle(): Int? = reported().headUpAngle

    /** True while the fan and Reset take input: the glasses reported the switch ON and an angle. */
    fun fanEnabled(): Boolean = reported().let { it.headUp == true && it.headUpAngle != null }

    /** Writes the switch [on], the switch frame alone; false when it was refused or the switch is not read yet. */
    fun setSwitch(on: Boolean): Boolean = switchState() != null && switchWriter(on)

    /** Sends [degrees] while [fanEnabled]; false when the fan is disabled or the write was refused. */
    fun send(degrees: Int): Boolean = fanEnabled() && angleWriter(degrees)

    /** `Reset to default`: 30 degrees through the same write as [send]. */
    fun reset(): Boolean = send(RESET_DEGREES)
}
