// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.bluetooth.BluetoothGattCallback
import android.content.Context
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.gate.CaseInbound
import app.hudcompanion.glasses.gate.FieldOne
import app.hudcompanion.glasses.gate.FrameGuard
import app.hudcompanion.glasses.gate.MicTap
import app.hudcompanion.glasses.gate.NativeAiChannel
import app.hudcompanion.glasses.gate.NativeAiEvent
import app.hudcompanion.glasses.gate.NativeAiInbound
import app.hudcompanion.glasses.gate.ProbeTap
import app.hudcompanion.glasses.gate.ScreenRelease
import app.hudcompanion.glasses.gate.SettingsWriter
import app.hudcompanion.glasses.gate.WidgetChoice
import app.hudcompanion.glasses.gate.WidgetEntries
import app.hudcompanion.glasses.gate.WidgetLink
import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.page.PageDriver
import app.hudcompanion.glasses.port.GlassesNotifications
import app.hudcompanion.glasses.port.NativeAiLink
import app.hudcompanion.glasses.port.NotificationWriter
import app.hudcompanion.glasses.text.link.LinkDropSink
import app.hudcompanion.glasses.text.link.LinkHint
import app.hudcompanion.glasses.text.link.LinkSupervisor
import app.hudcompanion.glasses.text.link.LinkVerdict
import app.hudcompanion.glasses.text.log.GlassesLog
import app.hudcompanion.glasses.text.log.MaskingLog
import app.hudcompanion.glasses.text.pin.PinGuard
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * [GlassesText] over the vendored driver. Order is the safety property: the frame gate is installed and the connect
 * veto raised before the driver object exists; the veto is lowered only by [connect] of the instance that owns
 * [DriverHooks.listener] (the driver's `connectById` lowers it for any driver, so nothing else may call it), and the
 * connect shim refuses every GATT callback that is not one of this instance's own two ([Hooks.owns]) and every device
 * whose address is not the pinned pair, or before a pin the bonded pair of this connect ([Hooks.admits], [PinGuard]).
 * [connect], [release] and the driver's `disconnect` run on [mainExecutor] (the main looper), where the driver runs
 * its queued scan-result bodies, so the veto check and the client store of such a body cannot interleave with them.
 * Every log line (driver lines and the gate's decision line) goes masked through the [GlassesLog] port.
 *
 * One live adapter per process: a new adapter releases the previous one before it takes the hooks, so a stale
 * adapter's late [release] neither raises the veto under the new one nor shuts down its page. The hand-over (release
 * the old one, install the gate, build the driver, take the listener) runs under one process-wide lock, so two adapters
 * built at once on two threads cannot interleave it. [connect] starts only from DISCONNECTED or ERROR: a repeated call
 * would make the driver open new clients over the live ones; from ERROR the driver disconnects first, because the
 * stop of one arm's connect can leave the other arm's client open.
 */
@Suppress("TooManyFunctions") // reason: one function per GlassesText port call
public class G2GlassesText internal constructor(
    private val appContext: Context,
    private val mainExecutor: Executor,
    links: Links,
    driverFactory: () -> TextDriver,
) : GlassesText {
    @Suppress("LongParameterList") // reason: the app's four ports plus the widget settings read and entry list
    public constructor(
        context: Context,
        permissionsGranted: () -> Boolean,
        log: GlassesLog,
        drops: LinkDropSink = LinkDropSink {},
        widget: () -> WidgetChoice = { WidgetChoice.DEFAULT },
        entries: WidgetEntries = WidgetEntries(),
    ) : this(
        context.applicationContext,
        mainLooperExecutor(),
        appLinks(context.applicationContext, log, drops, widget, entries),
        { G2TextDriver(context.applicationContext, permissionsGranted) },
    )

    private val mutableState = AdapterState({ sink.line(it) }) { screen.release() } // a line per state; base F5
    override val state: StateFlow<GlassesTextState> = mutableState.state

    private val slot = PictureSlot { mutableState.value == GlassesTextState.CONNECTED }
    override val picture: StateFlow<GlassesPicture?> get() = slot.flow

    private val released = AtomicBoolean(false)
    private val aiLog = links.log
    private val sink = MaskingLog(aiLog)
    private val pins = PinGuard(links.pins)
    private val hooks = Hooks()

    /** T1.441: the port releases the screen to the dashboard; T1.457: [widget] hears every take and release. */
    internal val screen: ScreenRelease = ScreenRelease { widget.screen(it) }
    private val widget = WidgetLink({ driver.widget }, mainExecutor, ::upkeepLive, links.widgetSetup(screen))

    /** T1.450: per-step timeouts, keep-alive liveness and the drop log of this adapter's link. */
    private val link = LinkSupervisor(links.clock, links.timer, links.drops) { mainExecutor.execute { failed(it) } }

    override val hint: StateFlow<LinkHint?> get() = link.hint

    /**
     * A step ran out of time (ERROR, the link goes down whole) or the keep-alive died (DISCONNECTED, same); an auth
     * unanswered after the 6 s soft wait goes on as ready, with the hint, and starts the widget run as an answer does.
     */
    private fun failed(verdict: LinkVerdict) {
        if (!owner()) return
        if (verdict == LinkVerdict.AuthUnacked) {
            sink.line(AdapterLines.AUTH_UNACKED)
            hooks.ready()
            widget.connected() // S0 of the widget run: weather and the entry list reach the dashboard on this link too
            return
        }
        sink.line("glasses: link failed ${verdict::class.simpleName}")
        widget.down()
        if (verdict == LinkVerdict.KeepAliveDead) {
            mutableState.moveUnlessFinal(GlassesTextState.DISCONNECTED)
        } else {
            toError()
        }
        slot.drop()
        hooks.close()
    }

    override fun linkBusy(on: Boolean) {
        if (owner() && state.value == GlassesTextState.CONNECTED) {
            link.priority = if (on) LinkSupervisor.PRIORITY_HIGH else LinkSupervisor.PRIORITY_BALANCED
            mainExecutor.execute { driver.priority(on) }
        }
    }

    private fun installGate() {
        val guard = FrameGuard() // one per adapter: installGate runs once, in init
        DriverHooks.gate =
            DriverHooks.FrameGate { serviceId, payload ->
                if (pins.writeFailed) { // after a failed pin write no frame at all (d8)
                    sink.line(AdapterLines.GATE_CLOSED)
                    return@FrameGate false
                }
                val decision = screen.narrow(guard.decide(serviceId, payload), serviceId, payload)
                sink.line(decision.line)
                if (decision.allowed) hooks.frameAllowed(serviceId, FieldOne.command(payload))
                decision.allowed
            }
    }

    private val inbound =
        MutableSharedFlow<NativeAiEvent>(extraBufferCapacity = AI_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** What the glasses sent on `0x07`, decoded by [NativeAiInbound]; only while this adapter owns the hooks. */
    internal val nativeAiEvents: SharedFlow<NativeAiEvent> = inbound.asSharedFlow()

    private val micTap = MicTap(sink::line) { owner() } // the glasses mic: packets only while collected and owned

    private val probeTap = ProbeTap(sink::line) { owner() } // T1.458 display-state probe, read-only services
    private val caseTap = CaseInbound { hooks.caseInfo(it) }

    /**
     * The native AI window for the app (T1.443): the decoded inbound events, the `0x07` send through the FrameGuard
     * rows of the driver's gate (false = not sent), and the mic packets. One object per adapter; a released adapter, or
     * one a newer adapter replaced, yields no event and no packet and sends nothing.
     */
    public val nativeAi: NativeAiLink =
        NativeAiChannel(
            tap = micTap,
            events = nativeAiEvents,
            writer = {
                val live = owner() && state.value == GlassesTextState.CONNECTED && !pins.writeFailed
                if (live) driver.nativeAiWriter else null
            },
            log = sink::line,
        )

    private fun installNativeAi() {
        DriverHooks.nativeAi = NativeAiInbound(aiLog) { if (owner()) inbound.tryEmit(widget.seen(it)) }
        DriverHooks.mic = micTap
        DriverHooks.probe = probeTap
        DriverHooks.case = caseTap
        widget.install() // T1.457: the inbound 0x01 / 0x0C sink of the driver
    }

    private val driver: TextDriver

    /** The glasses port of this adapter, if one was built on it (`port/G2GlassesPort`); at most one. */
    @Volatile internal var events: DriverEvents? = null

    /** T1.462: the display-settings writes of this adapter's driver (each frame through the gate). */
    internal val settingsWriter: SettingsWriter? get() = driver.settings

    internal val notificationWriter: NotificationWriter? get() = driver.notifications // [notices] hears deliveries
    internal var notices: GlassesNotifications? by hooks::deliveries

    /** The page calls of this adapter's driver. */
    internal val pageDriver: PageDriver get() = driver.page

    /** Counts the links that completed auth: a page declared in an older link is not on the glasses any more. */
    internal val linkNumber = AtomicInteger()

    init {
        // the field is set before `current` publishes this adapter, both under the lock (security gate r3 S2)
        synchronized(HAND_OVER) {
            current?.release() // one live adapter per process: the old one shuts down before this one takes the hooks
            installGate()
            installNativeAi()
            DriverHooks.linkClosed = true
            driver = driverFactory()
            DriverHooks.listener = hooks
            current = this
        }
        link.upkeep.actions = DriverLinkActions({ driver }, mainExecutor, ::upkeepLive, sink)
    }

    private fun owner(): Boolean = !released.get() && DriverHooks.listener === hooks

    private fun upkeepLive(): Boolean = owner() && state.value == GlassesTextState.CONNECTED // T1.450 upkeep

    override fun connect() {
        mainExecutor.execute { connectOnMain() }
    }

    @Suppress("ReturnCount") // reason: two guard exits (not the owner; not idle or Bluetooth off) before the connect
    private fun connectOnMain() {
        if (!owner()) {
            toError()
            return
        }
        val from = state.value
        // a second connect while connecting or connected would open two new clients over the live ones, unclosed;
        // after a failed pin write no new connect until a pin write has succeeded (fail closed, sec-N2)
        val idle = from == GlassesTextState.DISCONNECTED || from == GlassesTextState.ERROR
        if (!idle || pins.writeFailed) return
        if (!driver.bluetoothOn()) { // T1.450: no eternal Connecting with Bluetooth off; the policy retries
            sink.line(AdapterLines.BLUETOOTH_OFF)
            mutableState.value = GlassesTextState.ERROR
            return
        }
        mutableState.newLink() // a link counted before (e.g. through the auth soft wait) is not this one
        mutableState.value = GlassesTextState.CONNECTING
        link.connectStarted(DriverHooks.autoConnect) // spec B-34: a background connect has no GATT time limit
        val started =
            try {
                if (from == GlassesTextState.ERROR) driver.disconnect() // closes a client the failed try left open
                val pair = pins.target { bondedOrHint() }
                pair?.let { driver.connect(it) } != null
            } catch (_: SecurityException) {
                false
            }
        if (!started) {
            link.down()
            mutableState.value = GlassesTextState.ERROR
        }
    }

    /** Spec B-03: the bonded pair, or none and the "Pair the glasses first" hint (nothing is dialled then). */
    private fun bondedOrHint() = driver.bondedPair().also { if (it == null) link.notBonded() }

    override fun showText(text: String) {
        if (owner() && state.value == GlassesTextState.CONNECTED) {
            events?.textPathUsed()
            screen.take() // an answer takes the screen back from the firmware dashboard
            driver.sendTextWall(text)
            slot.show(GlassesPicture.textWall(text))
        }
    }

    override fun clear() {
        if (owner() && state.value == GlassesTextState.CONNECTED) {
            events?.textPathUsed()
            driver.clearDisplay()
            slot.show(GlassesPicture.empty())
        }
    }

    /** Once only: a late call (an old screen's `onDestroy` after a newer adapter replaced it) does nothing. */
    override fun release() {
        if (!released.compareAndSet(false, true)) return
        DriverHooks.linkClosed = true // on the calling thread, before the shutdown frame is built
        // the mic hook goes only if it is still this adapter's (a newer one may own it); the collector ends
        synchronized(HAND_OVER) { if (DriverHooks.mic === micTap) DriverHooks.mic = null }
        synchronized(HAND_OVER) { if (DriverHooks.probe === probeTap) DriverHooks.probe = null }
        synchronized(HAND_OVER) { if (DriverHooks.case === caseTap) DriverHooks.case = null }
        micTap.close()
        mutableState.value = GlassesTextState.RELEASED
        widget.down()
        link.down()
        slot.drop()
        mainExecutor.execute {
            driver.sendShutdown()
            driver.disconnect()
        }
    }

    override fun forget(): Boolean = pins.forget().also { slot.drop() }

    /** ERROR unless released; the picture goes with the connection. */
    private fun toError() {
        mutableState.update { if (it == GlassesTextState.RELEASED) it else GlassesTextState.ERROR }
        slot.drop()
    }

    /** The driver's events; its log lines are read for two state markers, then masked into the log port. */
    @Suppress("TooManyFunctions") // reason: one override per DriverHooks.Listener event this adapter handles itself
    private inner class Hooks : ForwardingHooks() {
        override val context: Context get() = appContext
        override val supervisor: LinkSupervisor get() = link
        override val port: DriverEvents? get() = events

        override fun isOwner(): Boolean = owner()

        override fun line(text: String) = sink.line(text)

        override fun owns(callback: BluetoothGattCallback): Boolean = !released.get() && callback in driver.callbacks

        /** By address only: the shim never hands over the device, so an advert's name and serial cannot count. */
        override fun admits(address: String?): Boolean = !released.get() && pins.admits(address)

        override fun log(message: String) {
            if (message == READY) {
                mutableState.newLink() // a new auth sequence: a new link, even when the state never left CONNECTED
                slot.drop() // a new connection starts with no picture; CONNECTED waits for both arms' auth answers
            } else if (message.startsWith(DISCONNECTED)) {
                // T1.450: one arm dropped: DISCONNECTED, the live arm's client stays (no driver disconnect); the
                // app's reconnect policy re-opens only the dropped arm and re-auths both
                lost()
            }
            if (owner()) link.line(message)
            sink.line(honest(message))
            // both arms answered auth before this READY line and the state still says CONNECTING: count it now
            if (message == READY && state.value == GlassesTextState.CONNECTING && link.isUp) ready()
        }

        /** T1.450: both arms answered auth; this, the 6 s soft wait (spec B-09) and a later READY line go CONNECTED. */
        override fun linkAuthenticated() {
            if (!owner()) return
            link.authenticated()
            ready()
            widget.connected() // T1.457: S0 of the widget run
        }

        /**
         * Pins the pair once per link and goes CONNECTED; a late auth answer after the soft wait changes nothing, a
         * re-auth after a new READY line (a flap the state never showed) counts a new link, so the page resets.
         */
        fun ready() {
            if (!owner() || !mutableState.countLink()) return
            if (pins.authCompleted()) {
                linkNumber.incrementAndGet()
                mutableState.moveUnlessFinal(GlassesTextState.CONNECTED)
                link.priority = LinkSupervisor.PRIORITY_BALANCED
                mainExecutor.execute { driver.priority(false) } // BALANCED once connected (HIGH only for turns)
            } else {
                sink.line(PIN_NOT_STORED) // the error type only, no address
                toError()
                close()
            }
        }

        /** A connected or connecting link dropped: DISCONNECTED (idle, error, released stay as they are). */
        private fun lost() {
            mutableState.newLink() // the next auth belongs to the next link
            var dropped = false
            mutableState.update {
                dropped = it == GlassesTextState.CONNECTED || it == GlassesTextState.CONNECTING
                if (dropped) GlassesTextState.DISCONNECTED else it
            }
            if (dropped) slot.drop()
            widget.down()
        }

        override fun permissionMissing() = toError()

        /** Link down (timeout, dead keep-alive, failed pin write d8): veto up at once, then the driver goes down. */
        fun close() {
            if (!owner()) return
            DriverHooks.linkClosed = true // on the calling thread, before any later scan result runs
            mainExecutor.execute { driver.disconnect() }
        }

        override fun connectStopped() {
            toError()
            mainExecutor.execute { driver.stopScan() }
        }
    }

    internal companion object {
        private val HAND_OVER = Any() // held for the whole hand-over of the hooks from the old adapter to a new one

        /** The live adapter of the process; a new one releases it first (tests reset it to null). */
        @Volatile internal var current: G2GlassesText? = null

        /** Driver log lines that carry the link state; `GateInstallSourceTest` checks both against the driver. */
        const val READY = "G2: Auth sequence complete, glasses ready"
        const val DISCONNECTED = "G2: Disconnected "

        /** Our one line when the first auth was due to pin the pair and the store did not take it (state ERROR). */
        const val PIN_NOT_STORED = "glasses: pin not stored, the store refused the write"

        /** Decoded `0x07` events held for a slow collector; the oldest go first (a session times out anyway). */
        const val AI_BUFFER = 16
    }
}
