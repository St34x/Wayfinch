// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.GlassesTextState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/** One timer for [GlassesReconnect]: runs once after the delay on the caller's thread; the result cancels it. */
internal fun interface ReconnectTimer {
    fun after(
        delayMs: Long,
        run: () -> Unit,
    ): () -> Unit
}

/** Whether the user wants the glasses connected; survives a process kill (the sticky restart reads it). */
internal interface GlassesWishStore {
    var wanted: Boolean
}

/**
 * The app's own glasses reconnect policy (T1.344), the only owner of the retry timer: attempts after the waits of
 * [GlassesBackoff], none while away (presence says so, T1.268) or stopped. It is fed the adapter's state ([onState])
 * and calls [attempt] (a connect) when the timer fires and the adapter is idle, so there is never a second attempt
 * while one is in flight, and at most one timer is pending. After every attempt the next timer is armed at once and
 * cancelled when the state shows progress (connecting or connected), which also covers an attempt that fails before
 * any state event reaches here. The vendored driver's own 30 s re-scan is switched off by the adapter on a drop, so
 * this is the only timer. While an attempt shows CONNECTING (and the retry timer is cancelled) the same timer holds
 * the attempt's time limit ([connectingLimitMs]) instead, so there is still at most one pending timer.
 *
 * Not thread-safe: every call comes from the main looper (the caller's [timer] runs there too).
 */
@Suppress("TooManyFunctions") // reason: one entry point per input of the reconnect policy (user, session, adapter)
internal class GlassesReconnect(
    private val clock: () -> Long,
    private val timer: ReconnectTimer,
    private val wish: GlassesWishStore,
    private val attempt: () -> Unit,
) {
    /** T1.450: the jitter source of the waits (0..1); the real policy gets a random one, tests keep the midpoint. */
    var random: () -> Double = { GlassesBackoff.NO_JITTER }

    /**
     * T1.450 (spec B-32): true while no retry can help (no bonded pair, a Nearby permission missing, Bluetooth off):
     * no retry timer is armed then (halt); [bluetoothOn], the user's Connect or a session open try again. A check
     * that throws counts as not halted.
     */
    var halted: () -> Boolean = { false }

    private val backoff = GlassesBackoff(clock, { retryMaxMs() }, { waitingAfterMs() }) { random() }

    /** The longest wait of the ladder in ms (setting `link.retry_max_s`, default the spec's 10 s), read per wait. */
    var retryMaxMs: () -> Long = { GlassesBackoff.LADDER_MS.last() }

    /** No link this long (ms) = waiting for glasses (setting `link.waiting_after_s`, default 10 min); null = never. */
    var waitingAfterMs: () -> Long? = { GlassesBackoff.WAITING_AFTER_MS }

    /**
     * Base F4 #1: once per stretch of waiting for the glasses, right before its first background connect: the caller
     * drops the adapter, so both arms are closed and both are dialled by the background connect (an arm kept from the
     * last link would otherwise stay open and only the lost arm would wait for its advert).
     */
    var fresh: () -> Unit = {}

    /** Spec B-34: raises (waiting for glasses) or lowers the background connect of the next attempt. */
    var background: (Boolean) -> Unit = {}
    private var backgroundOn = false

    /**
     * Spec B-35: a background connect of the waiting mode is in flight; the user's Connect or the app opened replace
     * it by a direct one (the caller drops the adapter that holds it).
     */
    val inBackground: Boolean get() = backgroundOn && state == GlassesTextState.CONNECTING

    /** T1.450: attempts since the last link (drop log) and whether the policy is in low-duty "waiting for glasses". */
    val attemptNumber: Int get() = backoff.attempt
    val waitingForGlasses: Boolean get() = backoff.waiting()

    private val marks = MutableStateFlow(0L)

    /**
     * Spec B-36: [waitingForGlasses] now, and again when the 10-min mark passes with no event at all (a stuck
     * CONNECTING, a halt): a delay in the collector's coroutine, re-armed after every input of the policy. It is no
     * retry timer: the one [timer] stays the only one that can start an attempt.
     */
    val waiting: Flow<Boolean> =
        channelFlow {
            marks.collectLatest {
                send(backoff.waiting())
                val at = backoff.waitingAt()?.takeUnless { backoff.waiting() } ?: return@collectLatest
                delay(at - clock())
                send(backoff.waiting())
            }
        }.distinctUntilChanged()

    /**
     * The time limit of CONNECTING in ms for a direct attempt (setting `link.connecting_limit_s`); null = none. When
     * it runs out the attempt is dropped through [stuck] and the ladder goes on as after any failed attempt. A
     * background connect of the waiting mode keeps no time limit (spec B-34). A read that throws counts as none.
     */
    var connectingLimitMs: () -> Long? = { null }

    /** Drops the attempt that stayed CONNECTING past [connectingLimitMs] (the caller replaces the adapter). */
    var stuck: () -> Unit = {}
    private var cancelLimit: (() -> Unit)? = null

    /** T1.450 (spec B-74 `delay_ms`): the wait before the latest attempt; null after a fresh start (no wait yet). */
    @Volatile var lastDelayMs: Long? = null
        private set

    private val pending = MutableStateFlow<Long?>(null)

    /** T1.450 (spec B-22, B-31): the wait of the armed retry timer (`Reconnecting in N s`); null = none armed. */
    val nextDelayMs: StateFlow<Long?> = pending.asStateFlow()

    /** When the current stretch of waiting for the glasses was logged (`waiting_start`); null = not waiting. */
    private var waitingSince: Long? = null
    private var running = false
    private var away = false
    private var state = GlassesTextState.DISCONNECTED
    private var cancelPending: (() -> Unit)? = null
    private val idle get() = state == GlassesTextState.DISCONNECTED || state == GlassesTextState.ERROR

    /** The user asked to connect (the caller connects itself): remember the wish and watch the attempt. */
    fun connectRequested() {
        wish.wanted = true
        begin(CAUSE_CONNECT)
        schedule(CAUSE_CONNECT)
    }

    /** The user gave up (cancel, forget): no retries, now or after a restart. */
    fun giveUp() {
        wish.wanted = false
        sessionClosed()
    }

    /** The link session opens (also after a sticky restart): connect now when the user wants the glasses. */
    fun sessionOpened() {
        if (!wish.wanted) return
        begin(CAUSE_OPEN)
        tryAttempt()
    }

    /**
     * The link session closed (`Stop`): no retries; the wish stays, the next [sessionOpened] connects again. The
     * adapter is gone and will report nothing more, so the state is idle again (else the next open would see
     * CONNECTED or CONNECTING and attempt nothing) and the uptime stamp of that adapter is dropped.
     */
    fun sessionClosed() {
        running = false
        cancel()
        endLimit()
        state = GlassesTextState.DISCONNECTED
        backoff.forgetUp()
        setBackground(false)
        waitingEnded("stop")
    }

    /** Presence (T1.268): away = nothing is attempted; back in range = an attempt now, the waits start again. */
    fun setAway(isAway: Boolean) {
        away = isAway
        cancel()
        if (isAway) return
        restart("in_range")
        tryAttempt()
    }

    /** Spec B-32: the adapter reached `STATE_ON`: one attempt at once (the ladder from its start) while running. */
    fun bluetoothOn() {
        if (!running || away) return
        cancel()
        restart("bt_on")
        tryAttempt()
    }

    fun onState(next: GlassesTextState) {
        state = next
        endLimit()
        when (next) {
            GlassesTextState.CONNECTED -> {
                cancel()
                backoff.up()
                setBackground(false) // spec B-35: an arm connected, the waiting mode ends
                waitingEnded("connected")
            }

            GlassesTextState.CONNECTING -> {
                cancel()
                armLimit()
            }

            GlassesTextState.RELEASED -> {
                cancel()
            }

            GlassesTextState.DISCONNECTED, GlassesTextState.ERROR -> {
                backoff.down()
                if (halt) cancel() else schedule(next.name.lowercase()) // spec B-32: halt = no retry
            }
        }
        marks.value++ // the 10-min mark of [waiting] is read again
    }

    private fun begin(cause: String) {
        cancel()
        running = true
        away = false
        lastDelayMs = null
        restart(cause)
        setBackground(false) // spec B-35: a fresh start dials direct
    }

    /** The ladder and the 10 min start again ([cause] ends a waiting stretch); [waiting] reads the mark again. */
    private fun restart(cause: String) {
        backoff.reset()
        waitingEnded(cause)
        marks.value++
    }

    /** One `waiting_end` event with the stretch's length when a `waiting_start` was logged; [cause] = what ended it. */
    private fun waitingEnded(cause: String) {
        val since = waitingSince ?: return
        waitingSince = null
        GlassesLines().line("ev=waiting_end duration_ms=${clock() - since} cause=$cause")
    }

    /** A direct attempt's CONNECTING ends at [connectingLimitMs]; a background connect has none (spec B-34). */
    private fun armLimit() {
        if (backgroundOn || !running) return
        val limit = runCatching { connectingLimitMs() }.getOrNull()?.takeIf { it > 0 } ?: return
        cancelLimit =
            timer.after(limit) {
                cancelLimit = null
                GlassesLines().line("$CONNECTING_LIMIT_LINE limit_ms=$limit")
                runCatching { stuck() }
            }
    }

    private fun endLimit() {
        cancelLimit?.invoke()
        cancelLimit = null
    }

    private fun cancel() {
        cancelPending?.invoke()
        cancelPending = null
        pending.value = null
    }

    /** Arms the retry timer when none is; one `retry_scheduled` event per armed timer, [reason] = what armed it. */
    private fun schedule(reason: String) {
        if (halt) return
        if (!running || away || cancelPending != null) return
        val delay = backoff.delayMs()
        cancelPending =
            timer.after(delay) {
                cancelPending = null
                pending.value = null
                lastDelayMs = delay
                backoff.fired()
                tryAttempt()
            }
        pending.value = delay
        GlassesLines().line("ev=retry_scheduled attempt=${backoff.attempt} delay_ms=$delay reason=$reason")
    }

    private val halt: Boolean get() = runCatching { halted() }.getOrDefault(false)

    /**
     * One attempt when the adapter is idle, and the next timer at once (cancelled when the state shows progress). An
     * attempt that throws counts as a failed one: the next timer is armed and nothing leaves the timer's coroutine.
     * Spec B-34: while [waitingForGlasses] the attempt is a background connect (no scan, no time limit), so the timer
     * behind it only fires when that connect itself failed.
     */
    private fun tryAttempt() {
        if (!running || away || !idle) return
        val waiting = backoff.waiting()
        if (waiting && waitingSince == null) { // once per stretch without the glasses
            waitingSince = clock()
            GlassesLines().line("$WAITING_START attempt=${backoff.attempt}")
            runCatching { fresh() }
        }
        setBackground(waiting)
        runCatching { attempt() }
        schedule(CAUSE_ATTEMPT)
    }

    private fun setBackground(on: Boolean) {
        backgroundOn = on
        runCatching { background(on) }
    }

    internal companion object {
        /** A direct attempt stayed CONNECTING past `link.connecting_limit_s`: it is dropped, the ladder goes on. */
        const val CONNECTING_LIMIT_LINE = "glasses: connecting over the time limit, attempt dropped"

        /** The `waiting_start` event, logged once when the policy starts waiting for the glasses. */
        private const val WAITING_START = "ev=waiting_start"

        /** The causes of `retry_scheduled` / `waiting_end` named by more than one input. */
        private const val CAUSE_CONNECT = "connect"
        private const val CAUSE_OPEN = "open"
        private const val CAUSE_ATTEMPT = "attempt"
    }
}
