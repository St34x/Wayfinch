// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.hudcompanion.glasses.gate.ScreenRelease
import app.hudcompanion.glasses.gate.WidgetChoice
import app.hudcompanion.glasses.gate.WidgetEntries
import app.hudcompanion.glasses.gate.WidgetSetup
import app.hudcompanion.glasses.text.link.LinkActions
import app.hudcompanion.glasses.text.link.LinkDropSink
import app.hudcompanion.glasses.text.link.LinkTimer
import app.hudcompanion.glasses.text.log.GlassesLog
import app.hudcompanion.glasses.text.log.MaskingLog
import app.hudcompanion.glasses.text.pin.PinStore
import app.hudcompanion.glasses.text.pin.PrefsPinStore
import java.util.concurrent.Executor

/** The pin store and the log port of one [G2GlassesText]. */
@Suppress("LongParameterList") // reason: the ports of one adapter; all but the first two have defaults
internal class Links(
    val pins: PinStore,
    val log: GlassesLog,
    val drops: LinkDropSink = LinkDropSink {},
    val timer: LinkTimer = linkTimerThread(),
    val clock: () -> Long = android.os.SystemClock::elapsedRealtime,
    val widget: () -> WidgetChoice = { WidgetChoice.DEFAULT },
    val widgetTimer: LinkTimer = timer,
    val widgetEntries: WidgetEntries = WidgetEntries(),
) {
    /** T1.457: the ports of the adapter's dashboard-widget run (its log lines go to [log] with the payload hex). */
    fun widgetSetup(screen: ScreenRelease): WidgetSetup =
        WidgetSetup(widget, log, widgetTimer, clock, screen, widgetEntries)
}

/** The ports of the app's adapter: the pin store in app-private preferences, the app's log, drops and widget read. */
@Suppress("LongParameterList") // reason: the app's ports of one adapter, the widget read and its entry list
internal fun appLinks(
    app: Context,
    log: GlassesLog,
    drops: LinkDropSink,
    widget: () -> WidgetChoice,
    entries: WidgetEntries,
): Links =
    Links(
        PrefsPinStore { app.getSharedPreferences(PrefsPinStore.FILE, 0) },
        log,
        drops,
        widget = widget,
        widgetEntries = entries,
    )

/**
 * T1.450: the link upkeep's requests to the driver (spec B-20 time sync, B-15 RSSI read) run on [main], the driver's
 * looper, only while [live] (owner, CONNECTED); its log line goes to [sink] (masked).
 */
internal class DriverLinkActions(
    private val driver: () -> TextDriver,
    private val main: Executor,
    private val live: () -> Boolean,
    private val sink: MaskingLog,
) : LinkActions {
    override fun syncTime() {
        if (live()) main.execute { driver().syncTime() }
    }

    override fun readRssi(left: Boolean) {
        if (live()) main.execute { driver().readRssi(left) }
    }

    override fun note(line: String) = sink.line(line)
}

/** The link timer of the real adapter: one dedicated thread for the process, never the main looper. */
private val LINK_TIMER_HANDLER: Handler by lazy {
    Handler(
        android.os
            .HandlerThread("glasses-link-watch")
            .apply { start() }
            .looper,
    )
}

internal fun linkTimerThread(): LinkTimer =
    LinkTimer { delayMs, run ->
        val work = Runnable(run)
        LINK_TIMER_HANDLER.postDelayed(work, delayMs)
        val cancel: () -> Unit = { LINK_TIMER_HANDLER.removeCallbacks(work) }
        cancel
    }

internal fun mainLooperExecutor(): Executor {
    val handler = Handler(Looper.getMainLooper())
    return Executor { handler.post(it) }
}
