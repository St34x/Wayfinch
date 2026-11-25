// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.glasses.gate.SettingsWriter
import app.hudcompanion.glasses.page.G2Page
import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageLayout
import app.hudcompanion.glasses.page.PageOutcome
import app.hudcompanion.glasses.page.Refusal
import app.hudcompanion.glasses.text.DriverEvents
import app.hudcompanion.glasses.text.G2GlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * [GlassesPort] over the connection [G2GlassesText] owns (pinned pair, frame gate, veto); the page calls go through
 * `G2Page` and nothing else. One port per adapter. Rules that bit earlier tasks:
 * - one page per link: a link that completed auth after the page was declared (a driver replacement, a long
 *   disconnect) resets the page before the next call, so a stale baseline never marks a box `unchanged`;
 * - the text path ([G2GlassesText.showText] / `clear`) replaces the driver's page: the port forgets its page at once
 *   and says [GlassesEvent.PageLost], so the owner declares again instead of mixing the two paths on one page;
 * - `G2Page.pageSettled` is called when the create frame of a sent declare / relayout has passed the gate
 *   ([PageUpTracker]); a capture start reads [rebuildPending].
 *
 * Events come from the driver's typed callbacks only, never from log text (a hold: `Listener.sysEvent`, hunk H5). The
 * port logs nothing itself; for a hold from no known source it hands the adapter one fixed line.
 */
@Suppress("TooManyFunctions") // reason: the port surface (page calls, six settings calls since T1.462 / HEADUP-DRV)
public class G2GlassesPort(
    private val glasses: G2GlassesText,
    private val scope: CoroutineScope,
) : GlassesPort {
    private val lock = Any()
    private val shared =
        MutableSharedFlow<GlassesEvent>(
            extraBufferCapacity = EVENT_BUFFER,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    private val page = G2Page(glasses.pageDriver)
    private val tracker = PageUpTracker { page.pageSettled() }
    private var pageLink = NO_LINK
    private var linkIsUp = false

    override val events: Flow<GlassesEvent> = shared.asSharedFlow()
    override val micStreaming: Boolean = false
    override val rebuildPending: Boolean get() = page.rebuildPending
    override val picture: StateFlow<GlassesPicture?> get() = page.picture

    private val reported = MutableStateFlow(GlassesSettings.UNKNOWN)
    override val settings: StateFlow<GlassesSettings> = reported.asStateFlow()

    /** `0x09:1` frames the gate let through: a settings call is true only when all of its frames passed. */
    private val settingsPassed = AtomicInteger()

    /** `0x09:2` read frames the gate let through ([refreshSettings], NOTIF-COUNT). */
    private val readsPassed = AtomicInteger()

    private val hooks =
        object : DriverEvents {
            override fun battery(
                level: Int,
                charging: Boolean,
            ) {
                shared.tryEmit(EventMapping.battery(level, charging))
            }

            override fun touch(
                gesture: String,
                source: Int?,
            ) {
                EventMapping.gesture(gesture, source)?.let { shared.tryEmit(it) }
            }

            override fun sysEvent(
                type: Int,
                source: Int?,
            ): String? {
                val press = EventMapping.sysEvent(type, source)
                if (press != null) shared.tryEmit(press)
                return EventMapping.HOLD_DROPPED.takeIf { press == null && type == EventMapping.HOLD }
            }

            override fun frameAllowed(
                serviceId: Int,
                command: Int,
            ) {
                if (serviceId == HUB) tracker.frame(command)
                if (serviceId == SETTINGS && command == SETTINGS_WRITE) settingsPassed.incrementAndGet()
                if (serviceId == SETTINGS && command == SETTINGS_READ) readsPassed.incrementAndGet()
            }

            override fun deviceSettings(settings: GlassesSettings) {
                reported.update { it.merged(settings) }
            }

            // NOTIF-COUNT: the glasses' count changed and they push nothing for it, so ask (off the driver's thread)
            override fun notificationDelivered() {
                scope.launch { refreshSettings() }
            }

            override fun textPathUsed() {
                val had = synchronized(lock) { (page.layout != null).also { forgetPage() } }
                if (had) shared.tryEmit(GlassesEvent.PageLost)
            }

            override fun caseInfo(info: CaseInfo) {
                shared.tryEmit(info)
            }
        }

    init {
        glasses.events = hooks
        scope.launch {
            glasses.state.collect { state ->
                val up = state == GlassesTextState.CONNECTED
                if (up != linkIsUp) {
                    linkIsUp = up
                    if (!up) synchronized(lock) { forgetPage() } // no stale picture of a link that is gone
                    if (!up) reported.value = GlassesSettings.UNKNOWN // nor stale settings
                    shared.tryEmit(if (up) GlassesEvent.LinkUp else GlassesEvent.LinkDown)
                }
            }
        }
    }

    override fun declare(layout: PageLayout): PageOutcome = live { structural { page.declare(layout) } }

    override fun relayout(layout: PageLayout): PageOutcome = live { structural { page.relayout(layout) } }

    override fun releaseScreen(): PageOutcome =
        live {
            glasses.screen.release() // before the shutdown: the driver's page recovery must not take the screen back
            glasses.pageDriver.closePage()
            forgetPage()
            PageOutcome.Sent
        }

    override fun setText(
        id: String,
        text: String,
    ): PageOutcome = live { page.setText(id, text) }

    override fun setImage(
        id: String,
        image: PageImage,
    ): PageOutcome = live { page.setImage(id, image) }

    override fun setBrightness(level: Int): Boolean = write(frames = 2) { it.setBrightness(level) }

    override fun setAutoBrightness(on: Boolean): Boolean = write(frames = 1) { it.setAutoBrightness(on) }

    override fun setSilent(on: Boolean): Boolean = write(frames = 1) { it.setSilent(on) }

    override fun setPosition(
        height: Int,
        distance: Int,
    ): Boolean = write(frames = 2) { it.setPosition(height, distance) }

    override fun setHeadUp(on: Boolean): Boolean = write(frames = 1) { it.setHeadUp(on) }

    override fun setHeadUpAngle(degrees: Int): Boolean = write(frames = 2) { it.setHeadUpAngle(degrees) }

    override fun refreshSettings(): Boolean = write(frames = 1, counted = readsPassed) { it.read() }

    /**
     * Runs [call] on a live link's settings writer; true when exactly [frames] frames of [counted] (`0x09:1` writes by
     * default, `0x09:2` reads for [refreshSettings]) passed the gate during it (the gate decides on the calling thread,
     * inside the driver's packet build).
     */
    private fun write(
        frames: Int,
        counted: AtomicInteger = settingsPassed,
        call: (SettingsWriter) -> Unit,
    ): Boolean =
        synchronized(lock) {
            val writer = glasses.settingsWriter
            if (glasses.state.value != GlassesTextState.CONNECTED || writer == null) return false
            val before = counted.get()
            call(writer)
            counted.get() - before == frames
        }

    override fun release() {
        synchronized(lock) { forgetPage() }
        if (glasses.events === hooks) glasses.events = null
        glasses.release()
    }

    /** Runs [call] on a live link and a page of this link; refused with LINK_DOWN otherwise. */
    private fun live(call: () -> PageOutcome): PageOutcome =
        synchronized(lock) {
            if (glasses.state.value != GlassesTextState.CONNECTED) return PageOutcome.Refused(Refusal.LINK_DOWN)
            val link = glasses.linkNumber.get()
            if (link != pageLink) {
                forgetPage()
                pageLink = link
            }
            call()
        }

    private fun structural(call: () -> PageOutcome): PageOutcome {
        glasses.screen.take() // our page takes the screen back from the firmware dashboard (T1.441)
        tracker.begin()
        return call().also(tracker::returned)
    }

    private fun forgetPage() {
        page.reset()
        tracker.cancel()
    }

    private companion object {
        const val HUB = 0xE0
        private const val SETTINGS = 0x09
        private const val SETTINGS_WRITE = 1
        private const val SETTINGS_READ = 2
        const val EVENT_BUFFER = 64
        const val NO_LINK = -1
    }
}
