// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.state.GlassesState
import app.hudcompanion.uitokens.generated.FontScale

/** Why the quick row is (partly) disabled, in the priority of `10-phone-screens.md` 7.2: the first match wins. */
internal enum class QuickReason { IN_CASE, NOT_CONNECTED, NEEDS_CHECK }

/** Which of the three quick-row controls take input; a disabled one is shown at 38 %, never hidden. */
internal data class QuickEnabled(
    val brightness: Boolean,
    val silent: Boolean,
    val position: Boolean,
)

/**
 * Why the quick row is (partly) disabled (UX-APP-123; no reason text on Home since T1.263b r2, the reason only
 * decides [quickEnabled]): in the case, then not connected, then the glasses-settings gate (open since T1.462:
 * `GlassesSettingsGate.open()` is true) while connected; null when nothing is disabled.
 */
internal fun quickRowReason(
    glasses: GlassesState,
    gateOpen: Boolean,
): QuickReason? =
    when {
        glasses.isInCase -> QuickReason.IN_CASE
        !glasses.isConnected -> QuickReason.NOT_CONNECTED
        !gateOpen -> QuickReason.NEEDS_CHECK
        else -> null
    }

/**
 * The controls a [reason] leaves enabled: none for the first two reasons (all three write the glasses since T1.462,
 * so they are enabled only while the glasses are connected); with the gate closed Silent mode stays enabled while
 * Brightness and Screen position are disabled.
 */
internal fun quickEnabled(reason: QuickReason?): QuickEnabled =
    when (reason) {
        null -> QuickEnabled(brightness = true, silent = true, position = true)
        QuickReason.NEEDS_CHECK -> QuickEnabled(brightness = false, silent = true, position = false)
        QuickReason.IN_CASE, QuickReason.NOT_CONNECTED -> QuickEnabled(false, silent = false, position = false)
    }

/**
 * The measured inputs of the row plan, all in pixels: the fixed numbers of the spec (insets, icon, gaps) and the
 * measured widths and line heights of the texts (the caller measures with the real font at the real font scale).
 */
internal data class QuickRowMeasures(
    val gapPx: Int,
    val insetPx: Int,
    val sidesPx: Int,
    val iconPx: Int,
    val columnMinPx: Int,
    val valueWidthPx: Int,
    val labelWidthPx: Int,
    val titleLinePx: Int,
    val labelLinePx: Int,
    val innerGapPx: Int,
)

/** The decided row: [oneColumn], the Brightness column [columnPx], the small tile [smallPx], the row [heightPx]. */
internal data class QuickRowPlan(
    val oneColumn: Boolean,
    val columnPx: Int,
    val smallPx: Int,
    val heightPx: Int,
)

/**
 * The row geometry of `10-phone-screens.md` 7.2: cw = (content - 8) / 2, the small tiles (cw - 8) / 2 square, the row
 * height H = max((cw - 8) / 2, 12 + title line + 12, 12 + 24 + 4 + label line + 12) so a larger font grows it. The row
 * becomes one column when the font scale is at or over `font_scale.phone.stack` (150 %), a column is under the
 * minimum (156 dp), or any text does not fit on ONE line in its tile (never clipped, never ellipsized). The glasses
 * tile follows the same [QuickRowPlan.oneColumn] (round 7).
 */
internal fun planQuickRow(
    contentPx: Int,
    fontPercent: Int,
    m: QuickRowMeasures,
): QuickRowPlan {
    val column = (contentPx - m.gapPx) / 2
    val small = (column - m.gapPx) / 2
    val sliderFits = 2 * m.insetPx + m.iconPx + m.gapPx + m.valueWidthPx <= column
    val tileFits = m.labelWidthPx <= small - m.sidesPx
    val pad = m.insetPx
    val sliderHeight = 2 * pad + m.titleLinePx
    val tileHeight = 2 * pad + m.iconPx + m.innerGapPx + m.labelLinePx
    val one = fontPercent >= FontScale.Phone.STACK_PERCENT || column < m.columnMinPx || !sliderFits || !tileFits
    return QuickRowPlan(one, column, small, maxOf(small, sliderHeight, tileHeight))
}
