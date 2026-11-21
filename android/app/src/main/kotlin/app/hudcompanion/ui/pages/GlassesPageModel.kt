// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.service.GlassesController
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesFacts
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.deriveGlassesState
import app.hudcompanion.state.isLow

/** The four actions of the Glasses page (T1.386a); Bluetooth and permission actions come with T1.386b and c. */
internal enum class GlassesAction { PAIR, CONNECT, CANCEL, DISCONNECT }

/** The page's one primary action: what it does, its label key and whether it is the filled (else outlined) button. */
internal data class GlassesPrimary(
    val action: GlassesAction,
    val label: Int,
    val filled: Boolean,
)

/** The glasses battery line of the status card: the number and the `critical` colour mark of a low level. */
internal data class GlassesBatteryLine(
    val percent: Int,
    val low: Boolean,
)

/**
 * Everything PS-42 shows, already derived (`10-phone-screens.md` PS-42, `21-flows-device.md` section 3): the status
 * card ([name], [word], [battery], a bar while [connecting]), the [primary] action (null: none in this state), the
 * effect [caption], the Forget card ([forgetShown]: only with a stored pin, UX-DEV-29) and its failure line.
 */
internal data class GlassesPageModel(
    val state: GlassesState,
    val name: Int,
    val word: Int,
    val battery: GlassesBatteryLine?,
    val connecting: Boolean,
    val primary: GlassesPrimary?,
    val caption: Int?,
    val forgetShown: Boolean,
    val forgetFailed: Boolean,
)

/** The page for [facts] after [forgetFailed] (a Forget whose delete the store refused). */
internal fun glassesPageModel(
    facts: GlassesFacts,
    forgetFailed: Boolean,
): GlassesPageModel {
    val state = deriveGlassesState(facts)
    val level = (facts.battery as? BatteryPill.Level)?.takeIf { state.isConnected }
    val connecting = isConnecting(state, facts)
    return GlassesPageModel(
        state = state,
        name = if (facts.pinStored) R.string.app_glasses_name_g2 else R.string.app_glasses_none,
        word = glassesWordOf(state, pairing = connecting),
        battery = level?.let { GlassesBatteryLine(it.percent, facts.battery.isLow) },
        connecting = connecting,
        primary = primaryOf(state, connecting),
        caption = captionOf(state),
        forgetShown = facts.pinStored,
        forgetFailed = forgetFailed && facts.pinStored,
    )
}

/**
 * A connect is in progress: G4, or a first pairing connect, which stays G0 (no pin, `21-flows-device.md` 3.1) while the
 * controller's adapter is CONNECTING. The bar and Cancel follow the controller, not only the G-state (PS-42 rows 1-2).
 */
internal fun isConnecting(
    state: GlassesState,
    facts: GlassesFacts,
): Boolean =
    state == GlassesState.G4_CONNECTING ||
        (state == GlassesState.G0_NOT_PAIRED && facts.driver == GlassesTextState.CONNECTING)

/** One primary action per state: Cancel while [connecting], Pair with no pin, Disconnect connected, else Connect. */
internal fun primaryOf(
    state: GlassesState,
    connecting: Boolean,
): GlassesPrimary? =
    when {
        connecting -> outlined(GlassesAction.CANCEL, R.string.app_glasses_cancel)
        state == GlassesState.G0_NOT_PAIRED -> GlassesPrimary(GlassesAction.PAIR, R.string.app_glasses_pair, true)
        state.isConnected -> outlined(GlassesAction.DISCONNECT, R.string.app_glasses_disconnect)
        state in RETRYABLE -> GlassesPrimary(GlassesAction.CONNECT, R.string.app_glasses_connect, true)
        else -> null // G1 link off, G2 permission, G3 Bluetooth off: their actions are T1.386b / T1.386c
    }

private fun outlined(
    action: GlassesAction,
    label: Int,
): GlassesPrimary = GlassesPrimary(action, label, filled = false)

/** The paired, not connected states that offer Connect (G6 away, G9 idle) and the two failures (G7, G8). */
private val RETRYABLE =
    setOf(
        GlassesState.G6_AWAY,
        GlassesState.G7_SAVE_FAILED,
        GlassesState.G8_ERROR,
        GlassesState.G9_PAIRED_IDLE,
    )

/** The one line of effect or reason under the action (PS-42 row 3); none for G0 and while connecting. */
internal fun captionOf(state: GlassesState): Int? =
    when (state) {
        GlassesState.G1_LINK_OFF -> R.string.app_glasses_link_off_note
        GlassesState.G2_NO_PERMISSION -> R.string.app_glasses_no_permission_note
        GlassesState.G3_BLUETOOTH_OFF -> R.string.app_glasses_bt_off_note
        GlassesState.G6_AWAY -> R.string.app_glasses_away_note
        GlassesState.G7_SAVE_FAILED -> R.string.app_glasses_save_failed_note
        GlassesState.G8_ERROR -> R.string.app_glasses_error_note
        GlassesState.G9_PAIRED_IDLE -> R.string.app_glasses_idle_note
        GlassesState.G0_NOT_PAIRED, GlassesState.G4_CONNECTING -> null
        else -> R.string.app_glasses_disconnect_note // G5 and its in-case and low-battery sub-states
    }

/** Performs this action on [glasses]: Pair and Connect connect; Cancel and Disconnect end the wish and keep the pin. */
internal fun GlassesAction.perform(glasses: GlassesController) {
    when (this) {
        GlassesAction.PAIR, GlassesAction.CONNECT -> glasses.connect()
        GlassesAction.CANCEL, GlassesAction.DISCONNECT -> glasses.cancel()
    }
}

/**
 * The Forget flow behind PS-51 (UX-DEV-29..33): [ask] only opens the dialog and touches nothing; [cancel] (the
 * Cancel button, Back, a tap outside) closes it and changes nothing; [confirm] forgets and answers whether the store
 * took it. [failed] holds a refused delete for the line under the Forget card.
 */
internal class ForgetFlow(
    private val glasses: GlassesController,
) {
    var open: Boolean = false
        private set
    var failed: Boolean = false
        private set

    fun ask() {
        open = true
    }

    fun cancel() {
        open = false
    }

    fun confirm(): Boolean {
        open = false
        val done = glasses.forget()
        failed = !done
        return done
    }
}
