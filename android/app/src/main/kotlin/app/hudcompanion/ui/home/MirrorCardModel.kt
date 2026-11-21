// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.R
import app.hudcompanion.state.GlassesState
import app.hudcompanion.ui.pages.BatteryLine
import app.hudcompanion.ui.pages.HomeFacts
import app.hudcompanion.ui.pages.glassesTile

/**
 * Which panel the mirror card is in (`10-phone-screens.md` section 7.2, CODE-DIFF 47); [HIDDEN] is G0. Since GS-4
 * the panel decides only whether the card shows and its chip and TalkBack words; what it draws is the copy of the
 * glasses screen ([mirrorCopy]) and its colour the display state ([mirrorGreen]).
 */
internal enum class MirrorPanel {
    HIDDEN,

    /** G5, G5L. */
    LIVE,

    /** G5, G5L with Silent mode on. */
    PAUSED,

    /** G5c, G5d. */
    IN_CASE,

    /** G1-G4, G6-G9. */
    OFFLINE,
}

/**
 * The mirror card of one derived state (T1.412, spec 7.2 + round 3 state table + rounds 6-8), pure and Android-free:
 * [panel], the round-3 [chip] word (string key; null in G0; NOT drawn since round 6, kept so the table test pins the
 * chip of every state), the glasses tile's ONE [state] line (no reason line since T1.263b r2) and the battery text
 * [lines] (round 8 replaced the round-3 pill and secondary line by G, C, R text lines), and the TalkBack
 * [description] of the picture (null while hidden). No field ever holds a dash: a missing level is a missing line.
 */
internal data class MirrorCardModel(
    val panel: MirrorPanel,
    val chip: Int?,
    val state: Int,
    val lines: List<BatteryLine>,
    val description: Int?,
)

/**
 * The card for [facts]. [paused] is Silent mode (`hud.paused`, T1.419); it only sets the panel and its chip. [green]
 * is the colour rule of the copy ([mirrorGreen], GS-4): the TalkBack words say on only while it is green.
 */
internal fun mirrorCard(
    facts: HomeFacts,
    paused: Boolean = false,
    green: Boolean = false,
): MirrorCardModel {
    val panel = panelOf(facts.glasses, paused)
    val tile = glassesTile(facts)
    val description =
        when {
            panel == MirrorPanel.HIDDEN -> null
            panel == MirrorPanel.IN_CASE -> R.string.app_home_preview_in_case
            green -> R.string.app_home_preview_on
            else -> R.string.app_home_preview_off
        }
    return MirrorCardModel(panel, chipOf(panel, facts.glasses), tile.state, tile.lines, description)
}

private fun panelOf(
    state: GlassesState,
    paused: Boolean,
): MirrorPanel =
    when {
        state == GlassesState.G0_NOT_PAIRED -> MirrorPanel.HIDDEN
        state.isInCase -> MirrorPanel.IN_CASE
        !state.isConnected -> MirrorPanel.OFFLINE
        paused -> MirrorPanel.PAUSED
        else -> MirrorPanel.LIVE
    }

private fun chipOf(
    panel: MirrorPanel,
    state: GlassesState,
): Int? =
    when (panel) {
        MirrorPanel.HIDDEN -> null
        MirrorPanel.LIVE -> R.string.app_home_mirror_live
        MirrorPanel.PAUSED -> R.string.app_home_mirror_paused
        MirrorPanel.IN_CASE -> caseChip(state)
        MirrorPanel.OFFLINE -> R.string.app_home_mirror_offline
    }

private fun caseChip(state: GlassesState): Int =
    if (state == GlassesState.G5D_CHARGING_IN_CASE) {
        R.string.app_home_mirror_charging
    } else {
        R.string.app_home_mirror_in_case
    }

/**
 * What the card paints: whether the copy is green ([displayOn]: the glasses display is active, [mirrorGreen]) and
 * the ink [gain] (the brightness gain while green; 1 while grey: an off display is never scaled).
 */
internal data class MirrorLook(
    val displayOn: Boolean,
    val gain: Float,
)

/**
 * The look of [panel] (GS-4): null while the card is hidden (G0); otherwise the copy of the glasses screen in green
 * at the brightness [level] (0..100) when [green], else in grey, unscaled, in every panel (Silent, in the case, not
 * connected: the colour follows only the display state, [mirrorGreen]).
 */
internal fun mirrorLook(
    panel: MirrorPanel,
    green: Boolean,
    level: Int,
): MirrorLook? =
    when {
        panel == MirrorPanel.HIDDEN -> null
        green -> MirrorLook(displayOn = true, PreviewPixels.gainFor(level))
        else -> MirrorLook(displayOn = false, UNSCALED)
    }

private const val UNSCALED = 1f
