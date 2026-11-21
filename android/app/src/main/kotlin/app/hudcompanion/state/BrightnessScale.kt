// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import kotlin.math.roundToInt

/**
 * The Brightness slider's 1..100 against the firmware level (T1.462): [toGlasses] sends max(FLOOR, v x max / 100),
 * [toSlider] reads a reported level back onto the slider. `max` is the setting `glasses.brightness_max` (default
 * 100, the 0..100 scale the read-back of the references points to), so a hardware result of 1..50 or 0..42 is a
 * setting change, not a code change. [FLOOR] 2: the stock firmware clamps lower levels to 2 (survey, Faceclaw), and
 * the gate's settings row admits no level under it.
 */
internal object BrightnessScale {
    const val FLOOR = 2
    private const val SLIDER_MIN = 1
    private const val SLIDER_MAX = 100

    fun toGlasses(
        slider: Int,
        max: Int,
    ): Int {
        val top = max.coerceAtLeast(FLOOR)
        return (slider.coerceIn(SLIDER_MIN, SLIDER_MAX) * top / SLIDER_MAX.toDouble()).roundToInt().coerceIn(FLOOR, top)
    }

    fun toSlider(
        level: Int,
        max: Int,
    ): Int = (level * SLIDER_MAX / max.coerceAtLeast(FLOOR).toDouble()).roundToInt().coerceIn(SLIDER_MIN, SLIDER_MAX)
}
