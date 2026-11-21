// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.glasses.text.GlassesTextState

/**
 * The derived glasses state (T1.381b; `21-flows-device.md` section 3, G9 from matrix C-S2-10, and the in-case
 * sub-states of G5 decided 2026-11-05, mockups round 3). Screens, the notification and the log read this and never the
 * driver enum (UX-DEV-10). [id] is the short name for log lines (`+glasses.state to=G9`).
 */
internal enum class GlassesState(
    val id: String,
) {
    G0_NOT_PAIRED("G0"),
    G1_LINK_OFF("G1"),
    G2_NO_PERMISSION("G2"),
    G3_BLUETOOTH_OFF("G3"),
    G4_CONNECTING("G4"),
    G5_CONNECTED("G5"),

    /** Connected, in the case, not charging: the `0x81` caseInfo said docked (`service/CaseWatch`). */
    G5C_IN_CASE("G5c"),

    /** Connected and charging. Assumption: the G2 charges only in its case, so the flag alone says "in case". */
    G5D_CHARGING_IN_CASE("G5d"),

    /** Connected, not charging, glasses battery low (the pill's `low`). */
    G5L_LOW_BATTERY("G5L"),

    /** Pin, away, wish set: retrying by itself. */
    G6_AWAY("G6"),
    G7_SAVE_FAILED("G7"),

    /** First pairing connect failed, no pin. With a pin an `ERROR` is never G8. */
    G8_ERROR("G8"),

    /** Pin stored, glasses wish off (after Cancel or Disconnect): "Connect", never "trying again by itself". */
    G9_PAIRED_IDLE("G9"),
    ;

    /** G5, G5c, G5d and G5L: the link is up. */
    val isConnected: Boolean get() = this in CONNECTED_FAMILY

    /** G5c and G5d: the quick tiles are disabled with the reason "Glasses are in the case". */
    val isInCase: Boolean get() = this == G5C_IN_CASE || this == G5D_CHARGING_IN_CASE

    /** False for G0, G7 and G8 (no pin): Home hides the mirror card and the quick row (operator R3-Q3; T1.412). */
    val hasPairedGlasses: Boolean get() = this != G0_NOT_PAIRED && this != G7_SAVE_FAILED && this != G8_ERROR
}

private val CONNECTED_FAMILY =
    setOf(
        GlassesState.G5_CONNECTED,
        GlassesState.G5C_IN_CASE,
        GlassesState.G5D_CHARGING_IN_CASE,
        GlassesState.G5L_LOW_BATTERY,
    )

/**
 * Why a first pairing ended without a pin: the pin write was refused (E66, G7) or the first connect failed (30 s
 * time-out, bond refused, driver error: E115, E116; G8).
 */
internal enum class PairFailure { SAVE_REFUSED, CONNECT_FAILED }

/**
 * Everything [deriveGlassesState] reads, all fresh facts (never a stored "granted", P-06, AP-5).
 *
 * @property linkWish the stored link wish (G1 when off); [glassesWish] the stored glasses wish (G9 when off).
 * @property pairFailure read only while no pin is stored; set by the pairing controller when a first pairing ends
 *   without a pin; memory only; cleared on the next Pair or Connect, on Forget, and when a pin is written.
 * @property inCase the in-case flag from the `0x81` caseInfo push; `null` = unknown (none on this link yet).
 * @property battery the pill from [batteryPill]; its `low` already excludes charging.
 */
internal data class GlassesFacts(
    val pinStored: Boolean,
    val linkWish: Boolean,
    val glassesWish: Boolean,
    val permissionGranted: Boolean,
    val adapterOn: Boolean,
    val driver: GlassesTextState,
    val pairFailure: PairFailure? = null,
    val charging: Boolean = false,
    val inCase: Boolean? = null,
    val battery: BatteryPill = BatteryPill.None,
)

/**
 * First matching row wins (`21-flows-device.md` 3.1): the no-pin rows first (G0, G7, G8), then the link wish (G1),
 * permission (G2), adapter (G3), then the driver state. A live first connect (`CONNECTING`, `CONNECTED`) beats a held
 * pairing failure. With a pin, `DISCONNECTED`, `ERROR` and `RELEASED` are G6 (wish set) or G9, never G8.
 */
internal fun deriveGlassesState(facts: GlassesFacts): GlassesState =
    when {
        !facts.pinStored -> noPinState(facts)
        !facts.linkWish -> GlassesState.G1_LINK_OFF
        !facts.permissionGranted -> GlassesState.G2_NO_PERMISSION
        !facts.adapterOn -> GlassesState.G3_BLUETOOTH_OFF
        else -> fromDriver(facts)
    }

/** No pin: G0, or G7 / G8 for a held first-pairing failure (read only here); a live first connect stays G0. */
private fun noPinState(facts: GlassesFacts): GlassesState {
    val liveFirstConnect = facts.driver == GlassesTextState.CONNECTING || facts.driver == GlassesTextState.CONNECTED
    return when {
        facts.pairFailure == null || liveFirstConnect -> GlassesState.G0_NOT_PAIRED
        facts.pairFailure == PairFailure.SAVE_REFUSED -> GlassesState.G7_SAVE_FAILED
        else -> GlassesState.G8_ERROR
    }
}

private fun fromDriver(facts: GlassesFacts): GlassesState =
    when (facts.driver) {
        GlassesTextState.CONNECTING -> GlassesState.G4_CONNECTING
        GlassesTextState.CONNECTED -> connectedState(facts)
        else -> awayState(facts)
    }

/** Charging first (the flag alone says "in case"), then an in-case flag, then low, then plain. */
private fun connectedState(facts: GlassesFacts): GlassesState =
    when {
        facts.charging -> GlassesState.G5D_CHARGING_IN_CASE
        facts.inCase == true -> GlassesState.G5C_IN_CASE
        facts.battery.isLow -> GlassesState.G5L_LOW_BATTERY
        else -> GlassesState.G5_CONNECTED
    }

private fun awayState(facts: GlassesFacts): GlassesState =
    if (facts.glassesWish) GlassesState.G6_AWAY else GlassesState.G9_PAIRED_IDLE

/** The glasses battery pill on Home and Settings > Glasses (H-16, H-19; UX-DEV-22..25). */
internal sealed interface BatteryPill {
    /** Unknown or out of range: no pill, never `0 %` (UX-DEV-23). */
    data object None : BatteryPill

    /** [low]: "G 12 % low" with the alert icon; always false while [charging] (the pill then shows the bolt). */
    data class Level(
        val percent: Int,
        val low: Boolean,
        val charging: Boolean,
    ) : BatteryPill
}

internal val BatteryPill.isLow: Boolean get() = this is BatteryPill.Level && low

internal const val LOW_BATTERY_AT = 15
internal const val LOW_BATTERY_CLEARS_AT = 20

/**
 * Low at 15 % or less, cleared at 20 % or when charging starts (hysteresis, F-DEV-06, E71, E125). [wasLow] is the
 * previous pill's `low`; an unknown reading yields [BatteryPill.None] (low false), so the next known level decides
 * afresh. Charging never shows low, but the level keeps showing.
 */
internal fun batteryPill(
    percent: Int?,
    charging: Boolean,
    wasLow: Boolean,
): BatteryPill {
    if (percent == null || percent !in 0..MAX_PERCENT) return BatteryPill.None
    val low = !charging && (percent <= LOW_BATTERY_AT || (wasLow && percent < LOW_BATTERY_CLEARS_AT))
    return BatteryPill.Level(percent, low, charging)
}

private const val MAX_PERCENT = 100
