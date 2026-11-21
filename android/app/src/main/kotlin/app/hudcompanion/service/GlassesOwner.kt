// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.SystemClock
import android.text.format.DateFormat
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.glasses.gate.WidgetChoice
import app.hudcompanion.glasses.gate.WidgetEntries
import app.hudcompanion.glasses.text.BackgroundConnect
import app.hudcompanion.glasses.text.G2GlassesText
import app.hudcompanion.glasses.text.GlassesPin
import app.hudcompanion.glasses.text.link.LinkDropSink
import app.hudcompanion.glasses.text.link.LinkHint
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.weather.WeatherProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * The one [GlassesController] of the process (T1.386a). Settings > Glasses and, in the debug and prototype builds, the
 * Prototype screen's controller both use it, so there is one adapter, one reconnect timer and one pin for the app. It
 * is built on first use on the main dispatcher (the controller's scope) from the real adapter, the stored glasses wish
 * and the pin reader; T1.450: a Connect holds the foreground service (`LinkService.holdForGlasses`), a turn holds a
 * wake lock.
 */
internal object GlassesOwner {
    /** The two runtime permissions the adapter needs (in the main manifest since T1.450, so release links too). */
    val NEARBY: Array<String> = arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)

    private var controller: GlassesController? = null

    /** Spec B-31: the cause of the last link end (from its drop record), for `Reconnecting after <cause>`. */
    private val lastCause = MutableStateFlow<DropCause?>(null)

    /** The reconnect policy of the built controller (main looper only); null before the first [controller] call. */
    private var policy: GlassesReconnect? = null

    /** Spec B-32: the Bluetooth adapter reached `STATE_ON` (the link service's receiver, main thread): try at once. */
    fun bluetoothOn() {
        policy?.bluetoothOn()
    }

    /** Spec B-32: no retry helps while Bluetooth is off, a Nearby permission is missing or no pair is bonded. */
    private fun haltNow(
        app: Context,
        glasses: GlassesController,
    ): Boolean {
        val btOn = runCatching { app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled }.getOrNull()
        return btOn == false || !granted(app) || glasses.hint.value == LinkHint.PAIR_FIRST
    }

    /**
     * T1.357c: called by the factory with each new adapter, on the main thread before it connects (the Home session
     * of the debug and prototype builds, set by their process wiring); null by default, so release builds no session.
     */
    @Volatile
    var adapterMade: ((G2GlassesText) -> Unit)? = null

    @Synchronized
    fun controller(context: Context): GlassesController =
        controller ?: build(context.applicationContext).also { controller = it }

    /** Tests install their own controller (null: the next [controller] call builds the real one). */
    @Synchronized
    fun install(replacement: GlassesController?) {
        controller = replacement
    }

    /** True when both Nearby permissions are granted now (a fresh fact each time, never stored). */
    fun granted(app: Context): Boolean = NEARBY.all { app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /**
     * T1.457 (spec widget-v1 section 7): the widget experiment's keys, read from the app settings at each run of it:
     * `glasses.widget_experiment`, `display.clock_24h` (SYSTEM = the phone's 24-hour setting) and `units.metric`.
     */
    private fun widgetChoice(app: Context): () -> WidgetChoice {
        val store = SettingsStore(PrefsSettingsStorage(app), SettingsLog {})
        return { WidgetChoice.of(store) { DateFormat.is24HourFormat(app) } }
    }

    /**
     * WIDGET-HIDE-EMPTY and the to-do widget feed: the widget entries, one list for the process, given to each new
     * adapter. Emptied at once below: it follows the open items of the phone's to-do list (`todo/TodoWidgetFeed`,
     * wired when the process's `TodoEntry` is built); the debug build's Settings > Debug row `Re-add test widget` is
     * the only path that adds the test entry.
     */
    val widgetEntries: WidgetEntries = WidgetEntries()

    init {
        widgetEntries.replace(emptyList()) // never the debug test entry in normal use
    }

    /** `link.connecting_limit_s` in ms, read at each CONNECTING; 0 = no limit (null). */
    private fun connectingLimitMs(app: Context): Long? {
        val store = SettingsStore(PrefsSettingsStorage(app), SettingsLog {})
        return store.get(SettingKeys.LINK_CONNECTING_LIMIT_S).takeIf { it > 0 }?.let { it * MS_PER_S }
    }

    private const val MS_PER_S = 1_000L

    private fun build(app: Context): GlassesController {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        lateinit var glasses: GlassesController // the policy's attempt is this controller's connect
        LinkTimers.keepAlive(app) // base F2 #12: the keep-alive also runs while the phone sleeps
        val reconnect =
            GlassesReconnect(SystemClock::elapsedRealtime, LinkTimers.retry(app, scope), GlassesWish(app)) {
                glasses.attempt()
            }
        reconnect.random = { Random.nextDouble() } // T1.450: +-25 % jitter on every wait
        reconnect.halted = { haltNow(app, glasses) } // spec B-32
        reconnect.background = { BackgroundConnect.on = it } // spec B-34
        reconnect.connectingLimitMs = { connectingLimitMs(app) } // a direct CONNECTING ends, the ladder goes on
        reconnect.stuck = { glasses.dropStuck() }
        val store = { SettingsStore(PrefsSettingsStorage(app), SettingsLog {}) } // read again at each use
        reconnect.retryMaxMs = { store().get(SettingKeys.LINK_RETRY_MAX_S) * MS_PER_S } // `link.retry_max_s`
        // `link.waiting_after_s`; 0 = never wait for the glasses (null)
        reconnect.waitingAfterMs = {
            store().get(SettingKeys.LINK_WAITING_AFTER_S).takeIf { it > 0 }?.let { it * MS_PER_S }
        }
        reconnect.fresh = { glasses.freshStart() } // base F4 #1: waiting dials both arms
        policy = reconnect
        val drops = DropLog(app) { LadderNow(reconnect.attemptNumber, reconnect.lastDelayMs) }
        val sink =
            LinkDropSink {
                lastCause.value = dropCause(it.endedBy)
                drops.drop(it)
            }
        glasses =
            GlassesController(
                factory = {
                    val widget = widgetChoice(app) // T1.457: the widget experiment's settings read
                    val text = G2GlassesText(app, { granted(app) }, GlassesLines(), sink, widget, widgetEntries)
                    text
                        .also { NotificationWiring.adapterMade(app, it) } // the notification path takes each adapter
                        .also { adapterMade?.invoke(it) }
                },
                scope = scope,
                reconnect = reconnect,
                pinKept = { GlassesPin.stored(app) },
                hold = { LinkService.holdForGlasses(app, it) },
                wake = { TurnWakeLock.hold(app, it) },
            )
        reportStatus(app, scope, glasses, reconnect)
        WeatherProcess.follow(app, scope, glasses.state) // WEATHER-PHONE: a weather request on every connect
        return glasses
    }

    /**
     * Spec B-22: every change of the adapter's state, its hint and the armed retry wait goes to the notification
     * reading ([policyStatus], [glassesReading]); the wish is read at each change (no glasses wanted: no glasses
     * text); B-31: the cause of the last link end ([lastCause]) goes with the retry wait; B-36: the policy's
     * [GlassesReconnect.waiting] re-evaluates it when the 10-min mark passes with no other event. Each change of the
     * shade text is one line of the glasses log ([NotifyTextLog]).
     */
    private fun reportStatus(
        app: Context,
        scope: CoroutineScope,
        glasses: GlassesController,
        reconnect: GlassesReconnect,
    ) {
        val wish = GlassesWish(app)
        LinkBattery.textLog = NotifyTextLog({ it.text(app) }) { GlassesLines().line(it) }
        val statuses =
            combine(
                glasses.state,
                glasses.hint,
                reconnect.nextDelayMs,
                lastCause,
                reconnect.waiting,
            ) { state, hint, delay, after, _ ->
                withCause(policyStatus(state, hint, delay, reconnect), after)
            }
        scope.launch { statuses.collect { LinkBattery.report(glassesReading(LinkBattery.reading, it, wish.wanted)) } }
    }
}

/**
 * T1.450 (spec B-24): a partial wake lock held from the turn's WAKE_UP to its EXIT (and while its answer is sent),
 * never while idle; released on EXIT, on link loss and on error (`GlassesController.linkBusy` and its state watch).
 * No time ceiling (rules R10/R11: a turn has no length limit, so a ceiling would let the CPU sleep mid-turn); the
 * release paths above are the guard against a held lock.
 */
internal object TurnWakeLock {
    private var lock: PowerManager.WakeLock? = null

    @SuppressLint("WakelockTimeout") // no ceiling on purpose (R10/R11); released on EXIT, link loss and error
    @Synchronized
    fun hold(
        app: Context,
        on: Boolean,
    ) {
        val current =
            lock ?: app
                .getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hudcompanion:glasses-turn")
                ?.apply { setReferenceCounted(false) }
                ?.also { lock = it }
                ?: return
        if (on) {
            current.acquire()
        } else if (current.isHeld) {
            current.release()
        }
    }
}
