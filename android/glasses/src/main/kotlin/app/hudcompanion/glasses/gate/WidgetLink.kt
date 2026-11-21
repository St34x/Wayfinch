// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.WidgetHooks
import app.hudcompanion.glasses.text.link.LinkTimer
import app.hudcompanion.glasses.text.log.GlassesLog
import app.hudcompanion.glasses.text.log.LogMask
import java.util.concurrent.Executor

/** The ports one [WidgetLink] runs on: the settings read, the raw log port, the timer, the clock, the screen latch. */
internal data class WidgetSetup(
    val choice: () -> WidgetChoice,
    val log: GlassesLog,
    val timer: LinkTimer,
    val clock: () -> Long,
    val screen: ScreenRelease,
    val entries: WidgetEntries = WidgetEntries(),
)

/**
 * The adapter side of the dashboard-widget experiment (T1.457): one [WidgetRun] per adapter, fed with the link's
 * events, the Even AI window and the screen latch, and installed as the inbound `0x01` / `0x0C` sink of the driver
 * ([WidgetHooks.sink]). Every frame goes on the driver's looper ([main]) through the driver's [port], only while
 * [live] (this adapter owns a CONNECTED link); its log lines keep the payload hex ([LogMask.keepHex]).
 */
internal class WidgetLink(
    private val port: () -> WidgetPort?,
    private val main: Executor,
    private val live: () -> Boolean,
    private val setup: WidgetSetup,
) : WidgetHooks.Sink {
    /** The run's timer tasks run on [main] (the main looper in the app), as the adapter's link steps do. */
    private val onMain = LinkTimer { delayMs, task -> setup.timer.after(delayMs) { main.execute(task) } }
    private val run = WidgetRun(Host(), setup.screen, onMain, setup.clock)

    /** The read-only `0x1F` layout probe: asked once per connect, its answers only logged (never with hex). */
    private val probe = LayoutProbe({ setup.log.line(LogMask.mask(it)) }, onMain) { port().takeIf { live() } }

    /** S0: both arms answered auth or the auth soft wait passed; a driver without the widget seam runs nothing. */
    fun connected() {
        if (port() == null) return
        run.authenticated()
        // only on a live link: a connect that failed (pin not stored) queues nothing more on the main looper
        if (live()) main.execute { if (live()) probe.connected() }
    }

    /** The link went down (arm drop, dead link, disconnect, release). */
    fun down() {
        probe.down()
        run.linkDown()
    }

    fun screen(released: Boolean) = run.screen(released)

    /** The Even AI window event [event] goes to the run (WAKE_UP aborts a push, EXIT restarts it); returned as is. */
    fun seen(event: NativeAiEvent): NativeAiEvent = event.also(run::ai)

    /**
     * Takes the driver's inbound `0x01` / `0x0C` sink (the adapter calls it while it installs its hooks) and the app's
     * entry list's change hook (the newest adapter's run hears each change).
     */
    fun install() {
        WidgetHooks.sink = this
        WidgetHooks.layout = probe // the 0x1F answers go to the probe, never to the widget run
        setup.entries.onChange = run::listChanged
        DashboardWeather.changed = run::weatherChanged // WEATHER-PHONE: a new weather value goes out on change
    }

    override fun frame(
        serviceId: Int,
        payload: ByteArray,
        left: Boolean,
    ) = run.inbound(serviceId, payload.copyOf(), left)

    private inner class Host : WidgetHost {
        override val entries: WidgetEntries get() = setup.entries

        override fun choice(): WidgetChoice = setup.choice()

        override fun linkUp(): Boolean = live()

        override fun write(
            serviceId: Int,
            payload: ByteArray,
            left: Boolean,
        ) {
            if (!live()) return
            val copy = payload.copyOf()
            main.execute { if (live()) port()?.write(serviceId, copy, left) }
        }

        override fun nextMagic(): Int = port()?.nextMagic() ?: 0

        override fun heartbeat(): ByteArray = port()?.heartbeat ?: ByteArray(0)

        @Suppress("TooGenericExceptionCaught") // reason: a log line is never worth a lost frame; VM errors go on
        override fun line(text: String) {
            try {
                setup.log.line(LogMask.keepHex(text))
            } catch (e: VirtualMachineError) {
                throw e
            } catch (_: Throwable) {
                // the line is lost, the run goes on
            }
        }
    }
}
