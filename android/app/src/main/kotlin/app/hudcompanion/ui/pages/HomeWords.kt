// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.state.isLow

/**
 * Everything Home shows (PS-21, T1.383a), already derived: the Hermes row ([LinkRowState], T1.381a; on Home since
 * round 6 only as the Connecting progress bar), the stored [host] (null while none is known), the derived [glasses]
 * state (T1.381b), its [battery] reading, and the case and ring levels ([caseLevel]: the case's own charge of the
 * last caseInfo push while docked, `LinkBattery.Reading.caseLevel`; [ringLevel]: no source yet, a ring task; null
 * hides the line).
 */
internal data class HomeFacts(
    val link: LinkRowState,
    val host: String?,
    val glasses: GlassesState,
    val battery: BatteryPill,
    val caseLevel: Int? = null,
    val ringLevel: Int? = null,
    val pairing: Boolean = false,
)

/** One battery text line of the glasses tile: its key ("G %1$d %%" ...), the spoken key, the number, and [low]. */
internal data class BatteryLine(
    val text: Int,
    val spoken: Int,
    val percent: Int,
    val low: Boolean,
)

/**
 * The glasses tile (round 7; T1.263b r2): the ONE state line and the battery lines in the order G, C, R (none: no
 * battery block). No reason line under the state (operator 2026-11-09: no notices on Home).
 */
internal data class TileWords(
    val state: Int,
    val lines: List<BatteryLine>,
)

/** A case or ring level at or below this is low (`10-phone-screens.md` 7.2, the glasses pill's own threshold). */
internal const val LOW_LEVEL_PERCENT = 15

/**
 * The glasses tile (`10-phone-screens.md` section 7, rounds 7 and 8): the state word, then G while the glasses are
 * connected and a level is known (low = the pill's low mark, so it clears at 20 % or when charging), C ONLY while the
 * glasses are in the case and a case level is known, R while a ring level is known and the glasses are NOT in the
 * case (F4, lead ruling 2026-11-08, mockup D: in the case the lines are G + C only). Low is colour only: the visible
 * and the spoken text stay the same.
 */
internal fun glassesTile(facts: HomeFacts): TileWords {
    val g = (facts.battery as? BatteryPill.Level)?.takeIf { facts.glasses.isConnected }
    val case = facts.caseLevel?.takeIf { facts.glasses.isInCase }
    val ring = facts.ringLevel?.takeIf { !facts.glasses.isInCase } // F4: in the case G + C only
    val glassesLine =
        g?.let {
            line(R.string.app_home_battery_g2, R.string.app_home_battery_g2_spoken, it.percent).copy(low = it.low)
        }
    val lines =
        listOfNotNull(
            glassesLine,
            case?.let { line(R.string.app_glasses_battery_case, R.string.app_glasses_battery_case_spoken, it) },
            ring?.let { line(R.string.app_glasses_battery_ring, R.string.app_glasses_battery_ring_spoken, it) },
        )
    return TileWords(glassesWordOf(facts.glasses, facts.pairing), lines)
}

private fun line(
    text: Int,
    spoken: Int,
    percent: Int,
): BatteryLine = BatteryLine(text, spoken, percent, percent <= LOW_LEVEL_PERCENT)

/** The preview (round 6) is hidden with no glasses paired (G0). */
internal fun previewShown(state: GlassesState): Boolean = state != GlassesState.G0_NOT_PAIRED

/** The preview reads "on" only while connected out of the case (G5, G5L); every other state draws it off. */
internal fun previewOn(state: GlassesState): Boolean = state.isConnected && !state.isInCase

/**
 * The low mark kept for the next reading (review I4, decision of this row): an unknown reading keeps the last mark,
 * so a level that returns between 16 and 19 % after a gap is still low; a known level sets it.
 */
internal fun lowMarkAfter(
    wasLow: Boolean,
    battery: BatteryPill,
): Boolean = if (battery is BatteryPill.Level) battery.isLow else wasLow

/**
 * The Hermes word resource of [row] (PS-41 and the banners); its name is the row's [LinkRowState.word] key: every
 * row that is not up, connecting, refused, off or stopped reads "Not connected" (`app_home_link_not_connected`,
 * pinned for every row by `HomeWordsTest`).
 */
internal fun linkWordOf(row: LinkRowState): Int =
    when (row) {
        LinkRowState.UP -> R.string.app_home_link_connected
        LinkRowState.CONNECTING -> R.string.app_home_link_connecting
        LinkRowState.REFUSED -> R.string.app_home_link_not_accepted
        LinkRowState.STOPPED -> R.string.app_home_link_off
        LinkRowState.NOT_RUNNING -> R.string.app_home_link_stopped
        else -> R.string.app_home_link_not_connected
    }

/**
 * The glasses tile's state line of [state] (`21-flows-device.md` section 3, in-case words of PS-21 7.2). T1.263b r2
 * (operator 2026-11-09: no notice or reason line on Home): a state the user must act on names itself in this ONE line:
 * Bluetooth off (G3), Not allowed (G2: Nearby devices), Could not connect (G7, G8), so it is not lost with the
 * reason line (supersedes review S1, Not connected + reason); G1, G6 and G9 read Not connected. T1.386d: [pairing]
 * (a first pairing connect: no pin, so the state stays G0, `21-flows-device.md` 3.1) reads Connecting; G0 idle,
 * scan and list keep Not paired.
 */
internal fun glassesWordOf(
    state: GlassesState,
    pairing: Boolean = false,
): Int =
    if (pairing && state == GlassesState.G0_NOT_PAIRED) R.string.app_home_glasses_connecting else stateWordOf(state)

private fun stateWordOf(state: GlassesState): Int =
    when (state) {
        GlassesState.G0_NOT_PAIRED -> R.string.app_home_glasses_none
        GlassesState.G2_NO_PERMISSION -> R.string.app_glasses_reason_no_permission_short
        GlassesState.G3_BLUETOOTH_OFF -> R.string.app_glasses_reason_bt_off_short
        GlassesState.G4_CONNECTING -> R.string.app_home_glasses_connecting
        GlassesState.G5_CONNECTED, GlassesState.G5L_LOW_BATTERY -> R.string.app_home_glasses_connected
        GlassesState.G5C_IN_CASE -> R.string.app_home_glasses_in_case
        GlassesState.G5D_CHARGING_IN_CASE -> R.string.app_home_glasses_charging_in_case
        GlassesState.G7_SAVE_FAILED, GlassesState.G8_ERROR -> R.string.app_glasses_reason_error_short
        else -> R.string.app_home_glasses_disconnected
    }
