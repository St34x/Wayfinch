// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.glasses.port.GlassesPort
import app.hudcompanion.glasses.port.GlassesSettings
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The glasses' display settings for the phone screens (T1.462): the [port] of the current adapter (set by the debug
 * and prototype builds' `idleHook` with each new adapter; null in a release build and before the first adapter, so
 * every write is refused there), the settings it last reported ([state], [publish], [follow]) and the glasses log
 * ([log]). Screens [listen] for a new report. Holds no glasses text and no user content.
 */
internal object GlassesControls {
    @Volatile var port: GlassesPort? = null

    @Volatile var log: (String) -> Unit = {}

    /** What the glasses reported last on this link; [GlassesSettings.UNKNOWN] without one. */
    @Volatile var state: GlassesSettings = GlassesSettings.UNKNOWN
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /**
     * A new report from the port: kept, then every listener runs. The adapter logs each read reply and push itself
     * (`settings: read ...`, `ForwardingHooks`), so a report equal to the last one is logged too. NOTIF-COUNT: its
     * unread count goes to the process mirror (`GlassesMirrorInput.Unread`); the port's UNKNOWN after a link drop
     * makes the mirror's count unknown again (Home: `--`).
     */
    fun publish(next: GlassesSettings) {
        state = next
        listeners.forEach { it() }
        GlassesMirrorProcess.holder.apply(GlassesMirrorInput.Unread(next.unread, System.currentTimeMillis()))
    }

    /**
     * A write the gate let through: its values replace the reported ones until the glasses report again (their
     * next read reply or push), so a tile shows what was just set; not logged as a read, every listener runs.
     */
    fun follow(written: GlassesSettings) {
        state = state.merged(written)
        listeners.forEach { it() }
    }

    /** Runs [listener] after every [publish] and [follow] until the returned handle is closed. */
    fun listen(listener: () -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    /** The screen [height] and [distance] (Screen position page): true when the port sent both frames. */
    fun setPosition(
        height: Int,
        distance: Int,
    ): Boolean {
        val sent = port?.setPosition(height, distance) ?: false
        log("settings: set height=$height distance=$distance ${outcome(sent)}")
        if (sent) follow(GlassesSettings(height = height, distance = distance))
        return sent
    }

    /**
     * The head-up switch alone (HeadUp page): true when the port sent its frame. Off sends no angle frame, so the
     * angle stays as it is on the glasses.
     */
    fun setHeadUp(on: Boolean): Boolean {
        val sent = port?.setHeadUp(on) ?: false
        log("settings: set headup=$on ${outcome(sent)}")
        if (sent) follow(GlassesSettings(headUp = on))
        return sent
    }

    /** The head-up angle in [degrees] (HeadUp page): the driver's write, the switch-on frame, then the angle frame. */
    fun setHeadUpAngle(degrees: Int): Boolean {
        val sent = port?.setHeadUpAngle(degrees) ?: false
        log("settings: set headup=true angle=$degrees ${outcome(sent)}")
        if (sent) follow(GlassesSettings(headUp = true, headUpAngle = degrees))
        return sent
    }

    /** The write line of the Brightness controls: the level sent (or kept, for an auto-only frame) and Auto. */
    fun settingsLine(
        level: Int,
        auto: Boolean,
        sent: Boolean,
    ): String = "settings: set brightness=$level auto=$auto ${outcome(sent)}"

    private fun outcome(sent: Boolean) = if (sent) "sent" else "refused"
}
