// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The state of one [G2GlassesText] and its one-count-per-link latch. Every change of the state writes one line
 * (`glasses: state CONNECTING -> CONNECTED`, enum names only) to [log], so the exported glasses log shows each step
 * of the adapter. The latch says whether the current link was counted (page reset, pin, CONNECTED): [countLink] is
 * true once per link, and [newLink] opens the next one; the adapter calls it at every connect start, on every drop
 * and on the driver's READY line, so a link that went up through the auth soft wait cannot leave it set for the next
 * link; each new link also calls [onNewLink] (the adapter gives the screen back to the firmware: no page of ours
 * outlives its link, base F5). Thread-safe: the state moves by compare-and-set, the latch is atomic.
 */
internal class AdapterState(
    private val log: (String) -> Unit,
    private val onNewLink: () -> Unit = {},
) {
    private val flow = MutableStateFlow(GlassesTextState.DISCONNECTED)
    private val counted = AtomicBoolean(false)

    val state: StateFlow<GlassesTextState> = flow.asStateFlow()

    var value: GlassesTextState
        get() = flow.value
        set(next) = update { next }

    /** Moves the state by [change] (retried on a concurrent move); a real change logs one line. */
    fun update(change: (GlassesTextState) -> GlassesTextState) {
        while (true) {
            val before = flow.value
            val next = change(before)
            if (flow.compareAndSet(before, next)) {
                if (next != before) log("$LINE$before -> $next")
                return
            }
        }
    }

    /** The next state, unless the adapter is RELEASED or in ERROR (those two stay). */
    fun moveUnlessFinal(next: GlassesTextState) =
        update { if (it == GlassesTextState.RELEASED || it == GlassesTextState.ERROR) it else next }

    /** A new link starts (a connect, a drop, a READY line): the next [countLink] counts it. */
    fun newLink() {
        counted.set(false)
        onNewLink()
    }

    /** True for the first call after [newLink] only: one link is counted once. */
    fun countLink(): Boolean = counted.compareAndSet(false, true)

    private companion object {
        private const val LINE = "glasses: state "
    }
}
