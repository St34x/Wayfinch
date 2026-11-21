// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import kotlin.math.pow

/**
 * WCAG 2 contrast of two opaque ARGB colours (T1.263b): the mirror lies on the page background with no card, so every
 * ink of it must read [MIN] or more on that background ([PreviewInk.of] lifts a dim live ink to it).
 */
internal object PreviewContrast {
    /** WCAG 1.4.11, non-text contrast: 3:1. */
    const val MIN = 3.0

    /** The contrast ratio of [a] and [b], 1.0 (same luminance) to 21.0 (black on white); alpha is ignored. */
    fun ratio(
        a: Int,
        b: Int,
    ): Double {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + FLARE) / (lo + FLARE)
    }

    private fun luminance(colour: Int): Double =
        RED * linear(colour ushr RED_SHIFT) + GREEN * linear(colour ushr GREEN_SHIFT) + BLUE * linear(colour)

    /** The linear light of the low 8 bits of [shifted] (one sRGB channel moved to the bottom). */
    private fun linear(shifted: Int): Double {
        val c = (shifted and CHANNEL_MASK) / MAX_CHANNEL
        return if (c <= KNEE) c / LINEAR_SLOPE else ((c + OFFSET) / (1 + OFFSET)).pow(GAMMA)
    }

    private const val FLARE = 0.05
    private const val KNEE = 0.03928
    private const val LINEAR_SLOPE = 12.92
    private const val OFFSET = 0.055
    private const val GAMMA = 2.4
    private const val CHANNEL_MASK = 0xFF
    private const val MAX_CHANNEL = 255.0
    private const val RED = 0.2126
    private const val GREEN = 0.7152
    private const val BLUE = 0.0722
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8
}
