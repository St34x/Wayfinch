// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.LinkHooks

/**
 * Base F2 #12: the timer the driver's keep-alive (`0x80:14` every 60 s, left arm then the right arm 2 s later) is
 * posted on, set by the app: one that also fires while the phone's CPU sleeps (the driver's own timer thread runs on
 * uptime, which stops in deep sleep: the operator's log showed 5-43 min gaps for a 60 s timer). Null (the default)
 * leaves the keep-alive on the driver's thread. The app holds the CPU for [HOLD_MS] after its timer fires, so the right
 * arm's keep-alive (posted on the driver's thread 2 s after the left one) is sent too. One process-wide value, the
 * driver's [LinkHooks.wake]; same pattern as [BackgroundConnect].
 */
public object KeepAliveWake {
    /** The right arm's 2 s lag plus 1 s for the main-looper hop of each send. */
    public const val HOLD_MS: Long = LinkHooks.KEEPALIVE_RIGHT_LAG_MS + 1_000L

    /** [after] runs its [Runnable] once after the delay (ms) and returns the cancel of that run; null = none. */
    public fun install(after: ((Long, Runnable) -> () -> Unit)?) {
        LinkHooks.wake = after
    }
}
