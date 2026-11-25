// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.state.GlassesMirrorInput.AiPhase
import app.hudcompanion.state.GlassesMirrorInput.AiText
import app.hudcompanion.state.GlassesMirrorInput.ArmReport
import app.hudcompanion.state.GlassesMirrorInput.Battery
import app.hudcompanion.state.GlassesMirrorInput.DashboardOpen
import app.hudcompanion.state.GlassesMirrorInput.DashboardToggle
import app.hudcompanion.state.GlassesMirrorInput.DisplayOn
import app.hudcompanion.state.GlassesMirrorInput.Firmware
import app.hudcompanion.state.GlassesMirrorInput.Foreground
import app.hudcompanion.state.GlassesMirrorInput.Forgot
import app.hudcompanion.state.GlassesMirrorInput.Gesture
import app.hudcompanion.state.GlassesMirrorInput.InCase
import app.hudcompanion.state.GlassesMirrorInput.Link
import app.hudcompanion.state.GlassesMirrorInput.PageShut
import app.hudcompanion.state.GlassesMirrorInput.Revoked
import app.hudcompanion.state.GlassesMirrorInput.ScreenReleased
import app.hudcompanion.state.GlassesMirrorInput.ScreenTaken
import app.hudcompanion.state.GlassesMirrorInput.Silent
import app.hudcompanion.state.GlassesMirrorInput.Unread
import app.hudcompanion.state.GlassesMirrorInput.WidgetsSent
import app.hudcompanion.state.GlassesMirrorInput.Worn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The one way [GlassesMirror] changes (spec section 4): pure, total, no clock of its own (the time is the input's
 * `atMs`). Every field an input sets gets that time in `updatedAt`; a field it does not set keeps value and stamp.
 */
internal fun reduceMirror(
    mirror: GlassesMirror,
    input: GlassesMirrorInput,
): GlassesMirror =
    when (input) {
        is GlassesMirrorInput.Status -> mirror.status(input)
        is GlassesMirrorInput.Lens -> mirror.lens(input)
        is GlassesMirrorInput.Ai -> mirror.ai(input)
        is GlassesMirrorInput.Life -> mirror.life(input)
    }

/**
 * The process's one mirror as one [StateFlow] (spec section 4): the glasses controller owns one and passes every
 * input to [apply] (wired by GS-3). [apply] is atomic, so inputs from several threads are never lost.
 */
internal class GlassesMirrorHolder(
    initial: GlassesMirror = GlassesMirror(),
) {
    private val flow = MutableStateFlow(initial)

    val mirror: StateFlow<GlassesMirror> = flow.asStateFlow()

    fun apply(input: GlassesMirrorInput) {
        flow.update { reduceMirror(it, input) }
    }
}

private fun GlassesMirror.status(input: GlassesMirrorInput.Status): GlassesMirror =
    when (input) {
        is Link -> linkChanged(input)
        is ArmReport -> armReported(input)
        is Battery -> batteryReported(input)
        is Silent -> copy(silent = input.on).stamped(input.atMs, MirrorField.SILENT)
        is Firmware -> firmwareReported(input)
        is InCase -> copy(inCase = input.inCase).stamped(input.atMs, MirrorField.IN_CASE)
        is Unread -> copy(unread = input.count).stamped(input.atMs, MirrorField.UNREAD)
        is Worn -> copy(worn = input.worn).stamped(input.atMs, MirrorField.WORN)
        is DisplayOn -> copy(displayOn = input.on).stamped(input.atMs, MirrorField.DISPLAY_ON)
    }

private fun GlassesMirror.lens(input: GlassesMirrorInput.Lens): GlassesMirror =
    when (input) {
        is ScreenTaken -> {
            copy(screen = ScreenOwner.OURS, ourPage = input.page, lastPage = input.page)
                .stamped(input.atMs, MirrorField.SCREEN, MirrorField.OUR_PAGE)
        }

        is ScreenReleased, is PageShut -> {
            copy(screen = ScreenOwner.FIRMWARE, ourPage = null)
                .stamped(input.atMs, MirrorField.SCREEN, MirrorField.OUR_PAGE)
        }

        is Foreground -> {
            copy(foreground = ForegroundMirror(input.type, input.atMs)).stamped(input.atMs, MirrorField.FOREGROUND)
        }

        is DashboardToggle -> {
            copy(dashboardToggles = dashboardToggles + 1).stamped(input.atMs, MirrorField.DASHBOARD_TOGGLES)
        }

        is DashboardOpen -> {
            copy(dashboardOpen = input.open).stamped(input.atMs, MirrorField.DASHBOARD_OPEN)
        }

        is Gesture -> {
            copy(lastGesture = GestureMirror(input.kind, input.arm, input.atMs))
                .stamped(input.atMs, MirrorField.GESTURE)
        }

        is WidgetsSent -> {
            copy(widgets = input.texts.toList()).stamped(input.atMs, MirrorField.WIDGETS)
        }
    }

/** IDLE and a new LISTENING drop the texts of the turn before; a text while IDLE is not kept. */
private fun GlassesMirror.ai(input: GlassesMirrorInput.Ai): GlassesMirror =
    when (input) {
        is AiPhase -> {
            if (input.phase == MirrorAiPhase.IDLE || input.phase == MirrorAiPhase.LISTENING) {
                copy(ai = AiMirror(input.phase)).stamped(input.atMs, MirrorField.AI_PHASE, MirrorField.AI_TEXT)
            } else {
                copy(ai = ai.copy(phase = input.phase)).stamped(input.atMs, MirrorField.AI_PHASE)
            }
        }

        is AiText -> {
            aiText(input)
        }
    }

private fun GlassesMirror.aiText(input: AiText): GlassesMirror {
    if (ai.phase == MirrorAiPhase.IDLE) return this
    val next =
        when (input.part) {
            AiPart.ASKED -> ai.copy(asked = input.text)
            AiPart.ANSWER -> ai.copy(answer = input.text)
        }
    return copy(ai = next).stamped(input.atMs, MirrorField.AI_TEXT)
}

/** Revoke: as `dropPages`, the pages and the agent text go (the phase stays: the session ends by its own input). */
private fun GlassesMirror.life(input: GlassesMirrorInput.Life): GlassesMirror =
    when (input) {
        is Revoked -> {
            copy(ourPage = null, lastPage = null, ai = ai.copy(asked = null, answer = null))
                .stamped(input.atMs, MirrorField.OUR_PAGE, MirrorField.AI_TEXT)
        }

        is Forgot -> {
            GlassesMirror()
        }
    }

/** A link that is not connected makes every "lens now" field UNKNOWN: the next link has to prove them again. */
private fun GlassesMirror.linkChanged(input: Link): GlassesMirror {
    val next = copy(link = input.state, hint = input.hint).stamped(input.atMs, MirrorField.LINK)
    if (input.state.isConnected) return next
    return next
        .copy(screen = null, ourPage = null, foreground = null, displayOn = null, dashboardOpen = null)
        .stamped(
            input.atMs,
            MirrorField.SCREEN,
            MirrorField.OUR_PAGE,
            MirrorField.FOREGROUND,
            MirrorField.DISPLAY_ON,
            MirrorField.DASHBOARD_OPEN,
        )
}

private fun GlassesMirror.armReported(input: ArmReport): GlassesMirror =
    when (input.side) {
        ArmSide.LEFT -> copy(arms = arms.copy(left = input.link)).stamped(input.atMs, MirrorField.ARM_LEFT)
        ArmSide.RIGHT -> copy(arms = arms.copy(right = input.link)).stamped(input.atMs, MirrorField.ARM_RIGHT)
    }

private fun GlassesMirror.firmwareReported(input: Firmware): GlassesMirror =
    when (input.side) {
        ArmSide.LEFT -> {
            copy(firmware = firmware.copy(left = input.version)).stamped(input.atMs, MirrorField.FIRMWARE_LEFT)
        }

        ArmSide.RIGHT -> {
            copy(firmware = firmware.copy(right = input.version)).stamped(input.atMs, MirrorField.FIRMWARE_RIGHT)
        }
    }

/** A level outside 0..100 and a null are "not reported": that field and its stamp stay. */
private fun GlassesMirror.batteryReported(input: Battery): GlassesMirror {
    val level = input.level?.takeIf { it in 0..MAX_PERCENT }
    val withLevel = if (level == null) this else copy(battery = level).stamped(input.atMs, MirrorField.BATTERY)
    val charging = input.charging ?: return withLevel
    return withLevel.copy(charging = charging).stamped(input.atMs, MirrorField.CHARGING)
}

private const val MAX_PERCENT = 100
