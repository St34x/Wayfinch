// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.glasses.gate.FakeNativeAiLink
import app.hudcompanion.glasses.page.CountingPageDriver
import app.hudcompanion.glasses.page.G2Page
import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageLayout
import app.hudcompanion.glasses.page.PageOutcome
import app.hudcompanion.glasses.page.Refusal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [GlassesPort] for tests: the same page rules (a real `G2Page` over a driver that only counts frames), every call
 * recorded with a timestamp and its outcome, events scripted with [emit], [linkUp] and [linkDown]. A declared page is
 * "up" at once ([rebuildPending] false after a sent declare / relayout) unless [settles] is false.
 */
@Suppress("TooManyFunctions") // reason: the port surface (six settings calls) plus the scripting calls
public class FakeGlasses(
    private val clock: () -> Long = System::currentTimeMillis,
    private val settles: Boolean = true,
) : GlassesPort {
    /** One recorded call: [text] is set for [Kind.SET_TEXT], [id] for the content calls. */
    public data class Op(
        val atMillis: Long,
        val kind: Kind,
        val id: String? = null,
        val text: String? = null,
        val outcome: PageOutcome? = null,
    )

    public enum class Kind { DECLARE, RELAYOUT, SET_TEXT, SET_IMAGE, RELEASE, RELEASE_SCREEN }

    /** One recorded settings call (T1.462): [kind] is the port method's name, [value] its arguments. */
    public data class SettingsWrite(
        val kind: String,
        val value: List<Int>,
    )

    private val driver = CountingPageDriver()
    private val page = G2Page(driver)
    private val recorded = CopyOnWriteArrayList<Op>()
    private val shared = MutableSharedFlow<GlassesEvent>(extraBufferCapacity = EVENT_BUFFER)
    private var up = false

    override val events: Flow<GlassesEvent> = shared.asSharedFlow()
    override val micStreaming: Boolean = false
    override val rebuildPending: Boolean get() = page.rebuildPending
    override val picture: StateFlow<GlassesPicture?> get() = page.picture

    private val reported = MutableStateFlow(GlassesSettings.UNKNOWN)
    override val settings: StateFlow<GlassesSettings> = reported.asStateFlow()
    private val writes = CopyOnWriteArrayList<SettingsWrite>()

    /** Every settings call so far, oldest first (refused ones too: the call's return value says which). */
    public val settingsWrites: List<SettingsWrite> get() = writes.toList()

    /** Every call so far, oldest first. */
    public val ops: List<Op> get() = recorded.toList()

    /** The fake native AI window of this glasses (T1.443): scripted events and mic packets, recorded `0x07` sends. */
    public val nativeAi: FakeNativeAiLink = FakeNativeAiLink()

    /** Scene frames the page handed to its driver. */
    public val frames: Int get() = driver.frames

    @Synchronized
    public fun emit(event: GlassesEvent) {
        shared.tryEmit(event)
    }

    /** The link completes auth: a fresh page, as on a new driver session. */
    @Synchronized
    public fun linkUp() {
        page.reset()
        up = true
        shared.tryEmit(GlassesEvent.LinkUp)
    }

    /** The glasses report [next] (a read reply or a silent push): merged into [settings]. */
    public fun pushSettings(next: GlassesSettings) {
        reported.value = reported.value.merged(next)
    }

    @Synchronized
    public fun linkDown() {
        up = false
        reported.value = GlassesSettings.UNKNOWN
        page.reset()
        shared.tryEmit(GlassesEvent.LinkDown)
    }

    override fun declare(layout: PageLayout): PageOutcome = run(Kind.DECLARE) { page.declare(layout) }.also(::settle)

    override fun relayout(layout: PageLayout): PageOutcome = run(Kind.RELAYOUT) { page.relayout(layout) }.also(::settle)

    override fun setText(
        id: String,
        text: String,
    ): PageOutcome = run(Kind.SET_TEXT, id, text) { page.setText(id, text) }

    override fun setImage(
        id: String,
        image: PageImage,
    ): PageOutcome = run(Kind.SET_IMAGE, id) { page.setImage(id, image) }

    @Synchronized
    override fun release() {
        up = false
        page.reset()
        recorded += Op(clock(), Kind.RELEASE)
    }

    @Synchronized
    override fun releaseScreen(): PageOutcome =
        run(Kind.RELEASE_SCREEN) {
            page.reset()
            PageOutcome.Sent
        }

    override fun setBrightness(level: Int): Boolean = record("setBrightness", level)

    override fun setAutoBrightness(on: Boolean): Boolean = record("setAutoBrightness", if (on) 1 else 0)

    override fun setSilent(on: Boolean): Boolean = record("setSilent", if (on) 1 else 0)

    override fun setPosition(
        height: Int,
        distance: Int,
    ): Boolean = record("setPosition", height, distance)

    override fun setHeadUp(on: Boolean): Boolean = record("setHeadUp", if (on) 1 else 0)

    override fun setHeadUpAngle(degrees: Int): Boolean = record("setHeadUpAngle", degrees)

    /** A settings read writes nothing, so it is not in [settingsWrites]; true while the link is up. */
    override fun refreshSettings(): Boolean = up

    private fun record(
        kind: String,
        vararg value: Int,
    ): Boolean = up.also { writes += SettingsWrite(kind, value.toList()) }

    @Synchronized
    private fun run(
        kind: Kind,
        id: String? = null,
        text: String? = null,
        call: () -> PageOutcome,
    ): PageOutcome {
        val outcome = if (up) call() else PageOutcome.Refused(Refusal.LINK_DOWN)
        recorded += Op(clock(), kind, id, text, outcome)
        return outcome
    }

    private fun settle(outcome: PageOutcome) {
        if (settles && outcome == PageOutcome.Sent) page.pageSettled()
    }

    private companion object {
        const val EVENT_BUFFER = 64
    }
}
