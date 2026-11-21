// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.content.Context
import app.hudcompanion.R
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.glasses.text.link.LinkHint

/** Spec B-22: the word of the glasses link the notification says (B-31 the retry wait, B-36 waiting, B-40, B-03). */
internal enum class GlassesWord { CONNECTED, CONNECTING, RECONNECTING, WAITING, CLOSE_VENDOR_APP, PAIR_FIRST }

/** One glasses link state for the notification: the word, for an armed retry its wait in whole s and the cause. */
internal data class GlassesStatus(
    val word: GlassesWord,
    val inSeconds: Int? = null,
    val after: DropCause? = null,
)

/** Spec B-31: the cause of the last link end, as a word of the notification (from the drop record's `ended_by`). */
internal enum class DropCause { SIGNAL, GLASSES, NO_REPLY, TIMEOUT, SETUP }

/** The [DropCause] of a drop record's `ended_by` (`radio`, `firmware`, `keepalive_miss`, ...); null for any other. */
internal fun dropCause(endedBy: String?): DropCause? =
    when (endedBy) {
        "radio" -> DropCause.SIGNAL
        "firmware" -> DropCause.GLASSES
        "keepalive_miss" -> DropCause.NO_REPLY
        "step_timeout" -> DropCause.TIMEOUT
        "mtu_low" -> DropCause.SETUP
        else -> null
    }

/**
 * Spec B-22: the glasses link state from the adapter's state, its hint, the policy's waiting mode (B-36) and the wait
 * of its armed retry timer (null = none armed); B-31: [after] = the cause of the last link end. Connected wins; a hint
 * (the Even app holds the glasses, no bonded pair) comes before the retry words, since no retry helps until the user
 * acts. NOTIF-1: [attempt] = the number of attempts since the last link ([GlassesReconnect.attemptNumber]); a
 * CONNECTING after a failed attempt is the glasses being away (in the case, out of range) and reads Waiting for
 * glasses, so Connecting is only the user's own fresh Connect. A pending background (autoConnect) connect needs no
 * argument: the policy makes one only while [waiting] is true, and [waiting] is checked first. A further link state (in
 * the case, charging) is one more branch of this `when`. Pure.
 */
@Suppress("LongParameterList") // reason: NOTIF-1 the fifth input (attempt) of one pure table
internal fun glassesStatus(
    state: GlassesTextState,
    hint: LinkHint?,
    waiting: Boolean,
    nextDelayMs: Long?,
    attempt: Int = 0,
): GlassesStatus =
    when {
        state == GlassesTextState.CONNECTED -> {
            GlassesStatus(GlassesWord.CONNECTED)
        }

        hint == LinkHint.CLOSE_VENDOR_APP -> {
            GlassesStatus(GlassesWord.CLOSE_VENDOR_APP)
        }

        hint == LinkHint.PAIR_FIRST -> {
            GlassesStatus(GlassesWord.PAIR_FIRST)
        }

        waiting || (state == GlassesTextState.CONNECTING && attempt > 0) -> {
            GlassesStatus(GlassesWord.WAITING)
        }

        state == GlassesTextState.CONNECTING -> {
            GlassesStatus(GlassesWord.CONNECTING)
        }

        else -> {
            GlassesStatus(GlassesWord.RECONNECTING, nextDelayMs?.let(::wholeSeconds))
        }
    }

/** Spec B-31: a retry status carries the cause of the last link end; every other status stays as it is. */
internal fun withCause(
    status: GlassesStatus,
    after: DropCause?,
): GlassesStatus = if (status.word == GlassesWord.RECONNECTING) status.copy(after = after) else status

/**
 * The shade's status with the policy [reconnect] read at the same moment as the adapter's flows (the call of
 * `GlassesOwner.reportStatus`): its waiting mode and the attempts since the last link, so a CONNECTING after a failed
 * attempt reads Waiting for glasses (NOTIF-1) and not Connecting.
 */
internal fun policyStatus(
    state: GlassesTextState,
    hint: LinkHint?,
    nextDelayMs: Long?,
    reconnect: GlassesReconnect,
): GlassesStatus = glassesStatus(state, hint, reconnect.waitingForGlasses, nextDelayMs, reconnect.attemptNumber)

/** A wait shown in whole seconds, rounded up (a 1.5 s wait reads `2 s`, never `1 s` too early). */
private fun wholeSeconds(ms: Long): Int = ((ms.coerceAtLeast(0) + MS_PER_S - 1) / MS_PER_S).toInt()

private const val MS_PER_S = 1_000L

/** The glasses words of the notification, as resources (the wait as a number placeholder only, the cause a word). */
internal class GlassesFormats(
    val word: (GlassesWord) -> String,
    val reconnectingIn: (Int) -> String,
    val withBattery: (String, String) -> String,
    val reconnectingAfter: ((DropCause, Int) -> String)? = null,
) {
    companion object {
        private val WORDS =
            mapOf(
                GlassesWord.CONNECTED to R.string.app_link_glasses_connected,
                GlassesWord.CONNECTING to R.string.app_link_glasses_connecting,
                GlassesWord.RECONNECTING to R.string.app_link_glasses_reconnecting,
                GlassesWord.WAITING to R.string.app_link_glasses_waiting,
                GlassesWord.CLOSE_VENDOR_APP to R.string.app_link_glasses_close_vendor_app,
                GlassesWord.PAIR_FIRST to R.string.app_link_glasses_pair_first,
            )
        private val CAUSES =
            mapOf(
                DropCause.SIGNAL to R.string.app_link_glasses_cause_signal,
                DropCause.GLASSES to R.string.app_link_glasses_cause_glasses,
                DropCause.NO_REPLY to R.string.app_link_glasses_cause_no_reply,
                DropCause.TIMEOUT to R.string.app_link_glasses_cause_timeout,
                DropCause.SETUP to R.string.app_link_glasses_cause_setup,
            )

        fun of(context: Context) =
            GlassesFormats(
                { context.getString(WORDS.getValue(it)) },
                { context.getString(R.string.app_link_glasses_reconnecting_in, it) },
                { state, battery -> context.getString(R.string.app_link_glasses_with_battery, state, battery) },
                { cause, s ->
                    context.getString(R.string.app_link_glasses_reconnecting_after, word(context, cause), s)
                },
            )

        private fun word(
            context: Context,
            cause: DropCause,
        ) = context.getString(CAUSES.getValue(cause))
    }
}

/**
 * Every format of the link notification text: the battery levels, the glasses words and the In case words ([case]:
 * the in-case and charging words shown while the glasses sit docked; null = no In case words, as before).
 */
internal class LinkFormats(
    val battery: BatteryFormats,
    val glasses: GlassesFormats,
    val case: CaseFormats? = null,
) {
    companion object {
        fun of(context: Context) =
            LinkFormats(BatteryFormats.of(context), GlassesFormats.of(context), CaseFormats.of(context))
    }
}

/**
 * Spec B-22: the notification text = the glasses link state while the glasses are wanted (`Connected · G2: 80%`,
 * `Reconnecting in 6 s`, `Waiting for glasses`, `Close the Even app`), the battery text alone otherwise (T1.345); while
 * the glasses sit in the case on a live link the In case words instead ([caseText]: `In case · charging 80%`). A
 * pure function of the reading's enum and numbers: no other text can reach the notification (SAT-PL-81).
 */
internal fun linkText(
    formats: LinkFormats,
    reading: LinkBattery.Reading,
): String {
    val inCase = formats.case?.let { caseText(it, reading) }
    val battery = batteryText(formats.battery, reading.g2, reading.r1)
    val status = reading.glasses
    val words = formats.glasses
    val seconds = status?.inSeconds
    return when {
        inCase != null -> inCase
        status == null -> battery
        status.word == GlassesWord.CONNECTED -> words.withBattery(words.word(status.word), battery)
        status.word == GlassesWord.RECONNECTING && seconds != null -> reconnecting(words, status.after, seconds)
        else -> words.word(status.word)
    }
}

/** Spec B-31: `Reconnecting after <cause>, next try in N s`; `Reconnecting in N s` while no cause is known. */
private fun reconnecting(
    words: GlassesFormats,
    after: DropCause?,
    seconds: Int,
): String {
    val withCause = words.reconnectingAfter
    return if (after == null || withCause == null) words.reconnectingIn(seconds) else withCause(after, seconds)
}

/**
 * Spec B-22: the reading after a glasses state change: [status] shown while the user wants the glasses ([wanted]),
 * none otherwise (the server link alone shows the battery text); `connected` follows the glasses.
 */
internal fun glassesReading(
    before: LinkBattery.Reading,
    status: GlassesStatus,
    wanted: Boolean,
): LinkBattery.Reading =
    if (wanted) {
        before.copy(connected = status.word == GlassesWord.CONNECTED, glasses = status)
    } else {
        before.copy(connected = false, glasses = null)
    }
