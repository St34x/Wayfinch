// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.LinkHooks
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The screen latch of one adapter (T1.441, T1.451): while it is released the vendor firmware owns the screen (its own
 * dashboard), so the page heartbeat (`0xE0:12`) and every page create, rebuild, image or text frame (`0xE0:0/7/3/5`;
 * the driver's own page recovery and reconcile loop too) stay on the phone. Our code takes the screen with [take]
 * (a port declare or relayout, a text-path answer) and gives it back with [release]. Only a narrowing on top of
 * [FrameGuard]: it denies, it never admits a row the guard denies; the shutdown frame (`0xE0:9`) always passes.
 * Starts RELEASED: at connect and at idle we hold no page and send no page heartbeat, so the stock dashboard is the
 * idle screen; the adapter releases it again at every new link (connect start, drop, READY line: a page of ours dies
 * with its link, base F5). The one exception (T1.457, spec widget-v1 section 6): while the widget push window is open
 * ([openPushWindow] .. [closePushWindow], steps S2-S6 of one connect), `0xE0:12` passes with the latch released;
 * `0xE0:0/3/5/7` stay held. [watch] hears every [take] (false) and [release] (true). Each latch also writes the
 * driver shim's [LinkHooks.pageHeld] (the latch of the live adapter, which is the last one built or moved), so the
 * driver builds no page heartbeat while the screen is the firmware's (base K-02, D-2).
 */
public class ScreenRelease(
    private val watch: (Boolean) -> Unit = {},
) {
    private val released = AtomicBoolean(true)
    private val held = AtomicInteger()
    private val pushWindow = AtomicBoolean(false)

    init {
        LinkHooks.pageHeld = true
    }

    /** True until [take], and again from [release]. */
    public val isReleased: Boolean get() = released.get()

    /** Frames held back since the start or the last [release] (heartbeats and creates). */
    public val heldFrames: Int get() = held.get()

    /** True while the widget push window is open. */
    public val isPushWindowOpen: Boolean get() = pushWindow.get()

    public fun release() {
        if (released.compareAndSet(false, true)) held.set(0)
        LinkHooks.pageHeld = true
        watch(true)
    }

    public fun take() {
        released.set(false)
        LinkHooks.pageHeld = false
        watch(false)
    }

    /** From here the page heartbeat `0xE0:12` passes with the latch released (the widget push, S2). */
    internal fun openPushWindow() = pushWindow.set(true)

    /** From here the released latch holds `0xE0:12` again (S6, or an abort of the push). */
    internal fun closePushWindow() = pushWindow.set(false)

    /** [decision] unchanged, or a `DENY ... reason=released` line (ids and sizes only) for a held hub frame. */
    public fun narrow(
        decision: GuardDecision,
        serviceId: Int,
        payload: ByteArray,
    ): GuardDecision {
        val command = FieldOne.command(payload)
        val hubRow = serviceId == HUB && command in HELD
        val pushBeat = command == HEARTBEAT && pushWindow.get()
        val holds = decision.allowed && released.get() && hubRow
        if (!holds || pushBeat) return decision
        held.incrementAndGet()
        return GuardDecision(false, decision.line.replaceFirst("ALLOW", "DENY") + " reason=released")
    }

    private companion object {
        const val HUB = 0xE0
        const val HEARTBEAT = 12
        val HELD = setOf(0, 3, 5, 7, HEARTBEAT) // page create, image, text, rebuild, page heartbeat (F5 #1, K-02)
    }
}
