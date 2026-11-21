// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.LinkHooks
import app.hudcompanion.glasses.text.link.LinkTimer
import java.util.Locale

/**
 * The connect sequence of the dashboard-widget experiment (T1.457, spec widget-v1 sections 4, 5 and 8). S0
 * [authenticated] arms it; S1, [SETTLE_MS] later, checks the key, the screen latch and the Even AI window; S2 opens
 * the push window and sends the hub heartbeat at once and every [LinkHooks.PAGE_HEARTBEAT_MS]; S3 the prelude
 * [PRELUDE_DELAY_MS] later; S4 the settings and S5 the list, each after the result of the step before; S6 closes the
 * push window and logs the summary. WEATHER-PHONE: when the app has a weather value and `weather.glasses` is on, its
 * frame goes between the settings and the list; with the widget key OFF the run is the prelude, the settings and the
 * weather (the dashboard setup the references send first; never the weather frame alone before it, security review
 * I-5), and a new value after S6 runs S2, the weather frame and S6 again ([weatherChanged]), with the setup first
 * when this connection has not sent it yet. Each frame waits [ACK_WAIT_MS] for its ack (same service, same magic,
 * either arm), is resent once with the same bytes, then counts as a timeout and the next step follows. Everything goes
 * to the right arm, except the answer to an inbound `0x01` command 3, which goes to the arm it came from (key ON only).
 * A WAKE_UP or our screen taken during S2-S5 aborts the run and restarts it from S1 after EXIT / the release; a link
 * loss aborts it until the next S0. WIDGET-HIDE-EMPTY: S2 takes the app's entries ([WidgetPlan]); with entries the
 * order keeps Reminders (4) and S5 sends them; with none, `widget.empty_mode` hide sends the order without 4 and no
 * list (count 0 when nothing is left), `no_tasks` one `No tasks` entry. An inbound `0x0C` tick report removes the
 * ticked entries; every change of the list runs the sequence again (at once when idle, after S6 when running).
 * Thread-safe: one lock; timers of an older run do nothing.
 */
@Suppress("TooManyFunctions") // reason: one function per step and per event of the sequence of the spec
internal class WidgetRun(
    private val host: WidgetHost,
    private val screen: ScreenRelease,
    private val timer: LinkTimer,
    private val clock: () -> Long,
) {
    private enum class Phase { IDLE, ARMED, WAIT_SCREEN, WAIT_AI, RUNNING, DONE }

    private enum class Step(
        val serviceId: Int,
    ) {
        PRELUDE(WidgetFrames.DASHBOARD),
        SETTINGS(WidgetFrames.DASHBOARD),
        WEATHER(WidgetFrames.DASHBOARD),
        LIST(WidgetFrames.QUICKLIST),
    }

    private class Pending(
        val step: Step,
        val magic: Long,
        val bytes: ByteArray,
    ) {
        var attempt = 1
        var sentAt = 0L
    }

    private val lock = Any()
    private var phase = Phase.IDLE
    private var aiOpen = false
    private var choice = WidgetChoice.DEFAULT
    private var plan = WidgetPlan.INITIAL
    private var again = false
    private var pending: Pending? = null
    private var generation = 0
    private val cancels = mutableListOf<() -> Unit>()
    private val results = mutableMapOf<Step, String>()
    private val queue = ArrayDeque<Step>() // the steps of this run still to send
    private var setupSent = false // this connection has sent the settings frame (the dashboard setup of the references)

    /** The app's weather for the glasses, or null when there is none or `weather.glasses` is off. */
    private fun weatherNow(): DashWeather? = host.weather()?.takeIf { host.choice().weather }

    /**
     * WEATHER-PHONE: the app published a new weather value. After S6 it runs S2, the weather frame and S6 (link up,
     * screen ours not taken, no AI window), with the prelude and the settings first when this connection has not sent
     * them; during a run the weather frame is queued once more; before S2 the run reads the new value when it starts;
     * with no link nothing (the next connect sends it); with `weather.glasses` off nothing at all.
     */
    @Suppress("ComplexCondition") // reason: the four push conditions of a run (value, link, screen, no AI window)
    fun weatherChanged() =
        synchronized(lock) {
            when (phase) {
                Phase.DONE -> {
                    if (weatherNow() != null && host.linkUp() && screen.isReleased && !aiOpen) {
                        val steps = listOf(Step.WEATHER)
                        begin(host.choice(), if (setupSent) steps else listOf(Step.PRELUDE, Step.SETTINGS) + steps)
                    } else {
                        held(WEATHER_CHANGE)
                    }
                }

                Phase.RUNNING -> {
                    if (Step.WEATHER !in queue) queue.addLast(Step.WEATHER)
                }

                else -> {
                    held(WEATHER_CHANGE)
                }
            }
        }

    /**
     * S0: both arms authenticated, or the 6 s auth soft wait passed without their answers (every connect, reconnect
     * and app restart); a run in progress is aborted first: a late auth answer after the soft wait re-arms the run.
     */
    fun authenticated() =
        synchronized(lock) {
            if (phase == Phase.RUNNING) abort(LINK) else cancelAll()
            setupSent = false
            arm()
        }

    /** An arm drop, a dead link, a disconnect or the adapter's release: nothing more until the next S0. */
    fun linkDown() =
        synchronized(lock) {
            if (phase == Phase.RUNNING) abort(LINK) else cancelAll()
            setupSent = false
            phase = Phase.IDLE
        }

    /** The screen latch moved: [released] true = the firmware owns the screen again. */
    fun screen(released: Boolean) =
        synchronized(lock) {
            if (released && phase == Phase.WAIT_SCREEN) {
                arm()
            } else if (!released && phase == Phase.RUNNING) {
                abort(PAGE)
                phase = Phase.WAIT_SCREEN
            }
        }

    /** The Even AI window: WAKE_UP opens a turn, EXIT closes it. */
    fun ai(event: NativeAiEvent) =
        synchronized(lock) {
            if (event is NativeAiEvent.WakeUp) {
                aiOpen = true
                if (phase == Phase.RUNNING) {
                    abort(AI_WINDOW)
                    phase = Phase.WAIT_AI
                }
            } else if (event == NativeAiEvent.Exit) {
                aiOpen = false
                if (phase == Phase.WAIT_AI) arm()
            }
        }

    /** The app's entry list changed: a new run at once when idle after S6, after S6 when one is running. */
    fun listChanged() =
        synchronized(lock) {
            // IDLE waits for S0; ARMED and the waits read the list at S2
            if (phase == Phase.RUNNING) {
                again = true
            } else if (phase == Phase.DONE) {
                arm(0L)
            } else {
                held(LIST_CHANGE)
            }
        }

    /** A change that starts no push now (no S0 yet, S2 still to come, or no push allowed): one line with the phase. */
    private fun held(change: String) =
        host.line(String.format(Locale.ROOT, HELD_LINE, change, phase.name.lowercase(Locale.ROOT)))

    /** One inbound `0x01` / `0x0C` payload from the left ([left]) or the right arm. */
    fun inbound(
        serviceId: Int,
        payload: ByteArray,
        left: Boolean,
    ) = synchronized(lock) {
        val command = FieldOne.command(payload)
        val fields = ProtoFields.read(payload)
        val magic = fields?.getOrNull(1)?.takeIf { it.isVarint(2) }?.value
        host.line(WidgetLines.rx(serviceId, command, payload, left))
        val waiting = pending?.takeIf { it.step.serviceId == serviceId && it.magic == magic }
        if (waiting != null) {
            acked(waiting, WidgetAcks.resultCode(serviceId, fields), left)
        }
        if (serviceId == WidgetFrames.DASHBOARD && command == WidgetFrames.RESPOND && magic != null) {
            answer(magic, fields, left)
        }
        if (serviceId == WidgetFrames.QUICKLIST && waiting == null) ticked(payload)
    }

    /** A tick report: each entry ticked done leaves the app's list; a tick of `No tasks` sends it again. */
    private fun ticked(payload: ByteArray) {
        WidgetTicks.completed(payload).forEach { uid ->
            host.line(String.format(Locale.ROOT, TICK_LINE, uid))
            if (uid == WidgetEntries.NO_TASKS.uid) listChanged() else host.entries.done(uid)
        }
    }

    private fun arm(delayMs: Long = SETTLE_MS) {
        phase = Phase.ARMED
        schedule(delayMs) { check() }
    }

    /** S1: the key, the link, our screen, the AI window; S2 when all four allow it (key OFF: only for a weather). */
    private fun check() {
        val now = host.choice()
        phase =
            when {
                !now.on && weatherNow() == null -> Phase.DONE.also { host.line(OFF) }
                !host.linkUp() -> Phase.IDLE
                !screen.isReleased -> Phase.WAIT_SCREEN
                aiOpen -> Phase.WAIT_AI
                else -> Phase.RUNNING
            }
        if (phase == Phase.RUNNING) begin(now, connectSteps(now))
    }

    /**
     * The frames of a connect: key ON the prelude, the settings, the weather (when there is one) and the list; key OFF
     * (and a weather) the prelude, the settings and the weather, never the weather frame without the setup before it.
     */
    private fun connectSteps(now: WidgetChoice): List<Step> =
        when {
            !now.on -> listOf(Step.PRELUDE, Step.SETTINGS, Step.WEATHER)
            weatherNow() == null -> listOf(Step.PRELUDE, Step.SETTINGS, Step.LIST)
            else -> listOf(Step.PRELUDE, Step.SETTINGS, Step.WEATHER, Step.LIST)
        }

    /** S2: the push window opens, the heartbeat starts; the first of [steps] follows [PRELUDE_DELAY_MS] later. */
    private fun begin(
        now: WidgetChoice,
        steps: List<Step>,
    ) {
        phase = Phase.RUNNING
        choice = now
        plan = WidgetPlan.of(host.entries, now)
        again = false
        results.clear()
        queue.clear()
        queue.addAll(steps)
        screen.openPushWindow()
        host.line(WidgetLines.beat("on"))
        beat()
        schedule(PRELUDE_DELAY_MS) { next() }
    }

    private fun beat() {
        host.write(WidgetFrames.HUB, host.heartbeat(), false)
        schedule(LinkHooks.PAGE_HEARTBEAT_MS) { beat() }
    }

    /** The next step of the run, or S6 when none is left. */
    private fun next() {
        val step = queue.removeFirstOrNull() ?: return end()
        send(step)
    }

    private fun send(step: Step) {
        val weather = weatherNow()
        if (step == Step.WEATHER && weather == null) return next() // the value went away meanwhile: nothing to send
        if (step == Step.SETTINGS) setupSent = true
        val magic = if (step == Step.PRELUDE) WidgetFrames.PRELUDE_MAGIC else host.nextMagic().toLong()
        val unit = if (choice.metric) WidgetFrames.CELSIUS else WidgetFrames.FAHRENHEIT
        val bytes =
            when (step) {
                Step.PRELUDE -> WidgetFrames.prelude()
                Step.SETTINGS -> WidgetFrames.settings(magic, choice.twelveHour, choice.metric, plan.order)
                Step.WEATHER -> WidgetFrames.weather(magic, checkNotNull(weather), unit)
                Step.LIST -> WidgetFrames.list(magic, plan.items)
            }
        val next = Pending(step, magic, bytes)
        pending = next
        transmit(next)
    }

    private fun transmit(frame: Pending) {
        frame.sentAt = clock()
        host.write(frame.step.serviceId, frame.bytes, false)
        host.line(WidgetLines.tx(frame.step.serviceId, frame.bytes, false, frame.magic) + " try=${frame.attempt}")
        schedule(ACK_WAIT_MS) { if (pending === frame) unanswered(frame) }
    }

    /** No ack within [ACK_WAIT_MS]: the same bytes once more, then a timeout and the next step. */
    private fun unanswered(frame: Pending) {
        if (frame.attempt == 1) {
            frame.attempt = 2
            transmit(frame)
            return
        }
        host.line(String.format(Locale.ROOT, TIMEOUT_LINE, frame.step.serviceId, frame.magic))
        pending = null
        finished(frame.step, TIMEOUT)
    }

    private fun acked(
        frame: Pending,
        code: Long,
        left: Boolean,
    ) {
        val rtt = clock() - frame.sentAt
        val svc = frame.step.serviceId
        host.line(String.format(Locale.ROOT, ACK_LINE, svc, frame.magic, code, rtt, WidgetLines.side(left)))
        pending = null
        finished(frame.step, if (code == 0L) OK else "$NACK$code")
    }

    private fun finished(
        step: Step,
        result: String,
    ) {
        results[step] = result
        if (step == Step.SETTINGS && plan.items.isEmpty()) hidden(result)
        next()
    }

    /** No list to send: the glasses' answer to the order without Reminders is logged and the list step is dropped. */
    private fun hidden(result: String) {
        val code = if (result == OK) "0" else result.removePrefix(NACK)
        host.line(String.format(Locale.ROOT, HIDDEN_LINE, plan.order.size, code))
        queue.remove(Step.LIST)
    }

    /**
     * S6: the heartbeat stops, the push window closes, the summary line (settings, list, weather as sent; key ON names
     * the list `none` when the settings went without one); a list change meanwhile runs it again.
     */
    private fun end() {
        cancelAll()
        heartbeatOff()
        val listed = choice.on && Step.SETTINGS in results
        val sent = listOf(Step.SETTINGS, Step.LIST, Step.WEATHER)
        val parts = sent.filter { it in results || (it == Step.LIST && listed) }
        val summary = parts.joinToString(" ") { "${it.name.lowercase(Locale.ROOT)}=${results[it] ?: NONE}" }
        host.line("widget-experiment: $summary")
        phase = Phase.DONE
        if (again) arm(0L)
    }

    private fun abort(reason: String) {
        cancelAll()
        pending = null
        heartbeatOff()
        host.line("widget-experiment: aborted reason=$reason")
    }

    private fun heartbeatOff() {
        if (!screen.isPushWindowOpen) return
        screen.closePushWindow()
        host.line(WidgetLines.beat("off"))
    }

    /** The answer to an inbound command 3: one F-ACK4 on the arm it came from, key ON and link up only. */
    private fun answer(
        magic: Long,
        fields: List<ProtoField>?,
        left: Boolean,
    ) {
        if (!host.choice().on || !host.linkUp()) return
        val reply = WidgetFrames.ack4(magic, WidgetAcks.packageId(fields))
        host.write(WidgetFrames.DASHBOARD, reply, left)
        host.line(WidgetLines.tx(WidgetFrames.DASHBOARD, reply, left, magic) + " try=1")
    }

    private fun schedule(
        delayMs: Long,
        step: () -> Unit,
    ) {
        val run = generation
        cancels += timer.after(delayMs) { synchronized(lock) { if (run == generation) step() } }
    }

    private fun cancelAll() {
        generation++
        cancels.forEach { it() }
        cancels.clear()
        pending = null
    }

    internal companion object {
        /** S1 after S0: after the driver's 4 x 200 ms auth steps and its init burst (spec widget-v1 section 4). */
        const val SETTLE_MS = 2_000L

        /** S3 after S2: the driver's own spacing of its init frames. */
        const val PRELUDE_DELAY_MS = 200L

        /** The ack wait of one frame (open-g2-hub `timeout_s=3.0`); a protocol value, it ends no user activity. */
        const val ACK_WAIT_MS = 3_000L

        const val OFF = "widget-experiment: off"
        private const val TIMEOUT_LINE = "widget_timeout svc=0x%02X magic=%d try=2"
        private const val ACK_LINE = "widget_ack svc=0x%02X magic=%d code=%d rtt_ms=%d arm=%s"
        private const val OK = "ok"
        private const val NACK = "nack "
        private const val NONE = "none"
        private const val TICK_LINE = "widget: tick uid=%d"
        private const val HIDDEN_LINE = "widget: settings count=%d ack=%s"
        private const val HELD_LINE = "widget: %s change, no push now phase=%s"
        private const val WEATHER_CHANGE = "weather"
        private const val LIST_CHANGE = "list"
        private const val TIMEOUT = "timeout"
        private const val LINK = "link"
        private const val PAGE = "page"
        private const val AI_WINDOW = "ai_window"
    }
}
