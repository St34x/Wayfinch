// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.text.GlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.glasses.text.link.LinkHint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The glasses controller of the process (T1.386a: moved from the Prototype screen's `ProtoGlasses` into the main
 * source set, so Settings > Glasses and the Prototype screen drive the same one): one [GlassesText] at a time, driven
 * from the main looper only (the adapter's construction, `connect`, `showText`, `clear`, `release` and `forget` are
 * not thread-safe against another adapter's connect). It calls only those five and shows text only while the adapter
 * is connected. The state it shows is the adapter's [GlassesText.state] and nothing else (never a driver log line).
 * [cancel] is the way out of CONNECTING for the user and the Disconnect of a connected link: release the
 * adapter, build a new one, and give up retrying (the pin stays); [dropStuck] ends a CONNECTING that ran past the
 * policy's time limit. [scope] runs on the main dispatcher. T1.344: with a
 * [reconnect] policy a drop or a failed attempt is retried with backoff while the
 * user wants the glasses (Connect sets the wish; Cancel, Disconnect and Forget clear it); without one nothing retries.
 * [pinKept] answers "is a pin stored" without building an adapter (the real one is `GlassesPin.stored`).
 */
@Suppress("TooManyFunctions", "LongParameterList") // reason: T1.263 S-1 dropPages is the 11th; T1.450: the holds
internal class GlassesController(
    private val factory: () -> GlassesText,
    private val scope: CoroutineScope,
    private val reconnect: GlassesReconnect? = null,
    private val hold: (Boolean) -> Unit = {},
    private val wake: (Boolean) -> Unit = {},
    private val pinKept: () -> Boolean = { false },
) {
    private val mirrored = MutableStateFlow(GlassesTextState.DISCONNECTED)
    private val shown = MutableStateFlow<GlassesPicture?>(null)
    private val hinted = MutableStateFlow<LinkHint?>(null)

    /** T1.450: the current adapter's plain hint for the user; null = none. */
    val hint: StateFlow<LinkHint?> = hinted
    private var current: GlassesText? = null
    private var watch: Job? = null

    val state: StateFlow<GlassesTextState> = mirrored

    /**
     * T1.263: what the current adapter's lens shows now ([GlassesText.picture], the page [show] and [clear] sent);
     * null on a new adapter until its first write, after [release] and [forget]. RAM only, agent text: never log it.
     */
    val picture: StateFlow<GlassesPicture?> = shown

    /**
     * T1.263: the last page any adapter of this controller showed (set before [picture] changes, so a collector of
     * [picture] reads both at once); it outlives a drop, a release and a new adapter, so Home can draw it in grey in
     * the case and while away. Null until the first write and after [forget]. RAM only, never logged or stored.
     */
    var lastPage: GlassesPicture? = null
        private set

    /** True while a glasses pin is stored: read from the store now, the pin itself never leaves the glasses module. */
    val pinStored: Boolean get() = pinKept()

    private fun adapter(): GlassesText = current ?: replace(null)

    /** Releases [old] before the next adapter exists (the constructor of the real one would release it as well). */
    private fun replace(old: GlassesText?): GlassesText {
        watch?.cancel() // the old adapter's RELEASED is not the screen's state
        turnEnded() // spec B-24: the old adapter's turn ends with it
        old?.release()
        val next = factory()
        current = next
        watch =
            scope.launch {
                launch { next.hint.collect { hinted.value = it } } // T1.450: e.g. "Close the Even app"
                launch {
                    next.picture.collect { page ->
                        lastPage = page ?: lastPage // an empty page (a clear) counts as well
                        shown.value = page
                    }
                }
                next.state.collect {
                    mirrored.value = it
                    reconnect?.onState(it)
                    if (it != GlassesTextState.CONNECTED) turnEnded() // spec B-24: link loss and error release
                }
            }
        return next
    }

    /** The user's Connect: also the wish the retries and the next session open read. */
    fun connect() {
        leaveBackground()
        reconnect?.connectRequested()
        hold(true) // T1.450: the foreground service runs for every glasses Connect (Settings > Glasses too)
        attempt()
    }

    /**
     * Spec B-35: the user's Connect and the app opened leave "waiting for glasses": a background connect in flight
     * (it has no time limit) is dropped with its adapter, so the policy's next attempt is a direct one on a new one.
     */
    private fun leaveBackground() {
        val policy = reconnect ?: return
        if (!policy.inBackground) return
        dropAttempt(policy)
    }

    /**
     * The policy's time limit of CONNECTING ran out (setting `link.connecting_limit_s`): the attempt is dropped with
     * its adapter and the policy hears an idle state, so its ladder arms the next attempt on a new adapter. Nothing
     * when the state moved on meanwhile.
     */
    fun dropStuck() {
        val policy = reconnect ?: return
        if (mirrored.value == GlassesTextState.CONNECTING) dropAttempt(policy)
    }

    /** Drops the current adapter and its attempt; the old adapter's RELEASED is not collected (see [replace]). */
    private fun dropAttempt(policy: GlassesReconnect) {
        replace(current)
        policy.onState(GlassesTextState.DISCONNECTED)
    }

    /**
     * Base F4 #1, the policy's [GlassesReconnect.fresh]: the waiting for the glasses starts on a new adapter, so an arm
     * the old one kept open is closed and the background connect dials both arms. The policy is idle and attempts
     * next itself, so it hears nothing here.
     */
    fun freshStart() {
        if (current != null) replace(current)
    }

    /**
     * One connect of the current adapter; the policy's retry as well. A throw (the real adapter's constructor when a
     * driver field is missing) is logged by its class only and shown as ERROR: it never leaves the main looper.
     */
    fun attempt() {
        runCatching { adapter().connect() }.onFailure {
            GlassesLines().line("glasses connect failed: ${it::class.simpleName}")
            mirrored.value = GlassesTextState.ERROR
        }
    }

    /** The link session opened: connects when the user wants the glasses (also after a restart of the process). */
    fun resume() {
        leaveBackground()
        reconnect?.sessionOpened()
    }

    /** Cancel while connecting and Settings > Glasses "Disconnect" while connected: the wish ends, the pin stays. */
    fun cancel() {
        reconnect?.giveUp()
        turnEnded()
        hold(false) // T1.450: the service lets the glasses go
        replace(current)
    }

    /** One `msg.out` text, unchanged; ignored unless the adapter is connected. */
    fun show(text: String) {
        current?.takeIf { it.state.value == GlassesTextState.CONNECTED }?.showText(text)
    }

    /**
     * T1.450 (spec B-24): a voice turn runs from WAKE_UP ([on] true) to EXIT ([on] false), its answer included: HIGH
     * connection priority and a partial wake lock meanwhile only; BALANCED and no wake lock otherwise. A turn needs
     * the link: [on] while not connected holds nothing, and the lock goes on EXIT, on any state but CONNECTED (link
     * loss, error, release) and on Disconnect. The voice path calls it at WAKE_UP and at EXIT.
     */
    fun linkBusy(on: Boolean) {
        val hold = on && current?.state?.value == GlassesTextState.CONNECTED
        if (hold) {
            turnBusy = true
            wake(true)
        } else {
            turnEnded()
        }
        current?.linkBusy(on)
    }

    private var turnBusy = false

    /** The turn's wake lock goes (once); nothing when no turn holds it. */
    private fun turnEnded() {
        if (!turnBusy) return
        turnBusy = false
        wake(false)
    }

    fun clear() {
        current?.takeIf { it.state.value == GlassesTextState.CONNECTED }?.clear()
    }

    /**
     * T1.263 (security S-1): the link was revoked, so no page of the old identity may stay for Home to draw: [picture]
     * and [lastPage] are dropped whatever the glasses' state (connected, away, released). The lens is [clear]ed apart.
     */
    fun dropPages() {
        shown.value = null
        lastPage = null
    }

    /**
     * T1.372 "Forget glasses": the link goes down now, whatever its state, and nothing of the glasses is kept: the wish
     * and the retry timer end, the pin is dropped, and a new idle adapter takes the old one's place, so the next
     * [connect] scans fresh and the policy's state is the new adapter's. The pin goes first, so a connect still in auth
     * cannot pin its pair after the forget. False when the store did not take the change: the pin may still be in
     * place (the link is down all the same). The Android bond is not touched: the platform has no public call for it.
     */
    fun forget(): Boolean {
        reconnect?.giveUp()
        hold(false) // T1.450: the service lets the glasses go
        lastPage = null // T1.263: forget keeps nothing of the glasses, no page for Home to draw either
        val old = current ?: return adapter().forget() // nothing was connected: only the pin to drop
        val dropped = old.forget()
        replace(old)
        mirrored.value = GlassesTextState.DISCONNECTED // not a tick later, when the new adapter's collector runs
        shown.value = null
        lastPage = null
        return dropped
    }

    /** T1.343 `Stop`: releases the adapter and ends the retries (the wish stays); a new [connect] builds a new one. */
    fun release() {
        reconnect?.sessionClosed()
        watch?.cancel()
        current?.release()
        current = null
        mirrored.value = GlassesTextState.DISCONNECTED
        shown.value = null // the last page stays: the glasses showed it last
    }
}
