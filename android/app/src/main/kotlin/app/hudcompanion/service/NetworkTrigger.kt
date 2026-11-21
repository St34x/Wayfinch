// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler

/**
 * The rate floor of `HermesLink.retryNow()` (T1.411 `RETRY_NOW_FLOOR`, internal to `:hermeslink`): a call sooner than
 * this after the last call that made an attempt is dropped. Measured on the link's clock (`LinkTiming.nanos`,
 * `System.nanoTime`). `LinkRetryFloorTest` pins this value to the real link's floor. Home's Try again stays disabled
 * this long after its attempt returned (T1.376b, review T1.411 I-3), so a tap is never swallowed by the floor.
 */
internal const val LINK_RETRY_FLOOR_MS = 5_000L

/**
 * T1.376b (review T1.411 I-4): an ask leaves the main thread at once, but reaches `retryNow()` later, on the session
 * worker. A deferred ask is due [NetworkReturn.FLOOR_MS] after the last ask; the margin keeps it past the link's floor
 * as long as the earlier ask's hop to the worker took at most this much longer than the deferred one's.
 */
private const val HOP_MARGIN_MS = 1_000L

private const val NANOS_PER_MS = 1_000_000L

/**
 * T1.374 R1-4 (UX-LINK-35, SEC-SPEC-16): when a default network returns, one "retry now" instead of the rest of the
 * backoff wait. The network of the moment the watch begins is the baseline (no ask for it); a new default network
 * after a loss, or a switch to another one, asks once. Asks are at least [floorMs] apart: one that comes sooner is
 * deferred to the end of the floor, and at most one waits, so a flapping network makes at most one ask per floor and
 * the last return is never lost. Since T1.411 the link drops a call within its own floor itself, so this floor is not
 * the rate limit (review T1.411 I-5): it only defers the trailing ask until the link takes it. Pure: the caller passes
 * the network handles and the clock, in milliseconds.
 */
internal class NetworkReturn(
    private val floorMs: Long = FLOOR_MS,
) {
    private var current: Long? = null
    private var lastAsk: Long? = null
    private var waiting = false

    /** The platform's first callback after a registration names the default network of that moment. */
    private var baseline = false

    /**
     * A new watch: [network] is the default network now (null: none); no ask waits. With a network, the next
     * [available] is the platform's report of it (whatever handle it carries) and asks nothing.
     */
    fun reset(network: Long?) {
        current = network
        waiting = false
        baseline = network != null
    }

    /** The delay before the ask, or null: the baseline, the same network as before, or an ask already waits. */
    fun available(
        network: Long,
        now: Long,
    ): Long? {
        val fresh = network != current && !baseline
        current = network
        baseline = false
        if (!fresh || waiting) return null
        waiting = true
        return lastAsk?.let { (it + floorMs - now).coerceAtLeast(0) } ?: 0
    }

    fun lost(network: Long) {
        if (network == current) current = null
    }

    /** The deferred or immediate ask ran at [now]. */
    fun asked(now: Long) {
        waiting = false
        lastAsk = now
    }

    companion object {
        /** The link's floor plus the worker hop margin: a deferred ask lands after the link's floor, not inside it. */
        const val FLOOR_MS = LINK_RETRY_FLOOR_MS + HOP_MARGIN_MS
    }
}

/**
 * The platform half of [NetworkReturn]: a default-network callback on [main], registered by [watch] while the link
 * session runs and removed by [unwatch] when it ends (R1-4). Each ask calls [retry] on [main]. A registration the
 * platform refuses leaves the link on its own backoff. Reads no store, starts nothing, logs nothing.
 *
 * One clock (review T1.411 I-4): the asks are timed on the link's own clock (`System.nanoTime`, `LinkTiming.nanos`;
 * like the `Handler`'s `uptimeMillis` it stops in deep sleep), not on `elapsedRealtime`: after a suspend inside the
 * window the deferred ask and the link's floor have moved by the same amount, so the ask is not dropped as too early.
 */
internal class NetworkTrigger(
    context: Context,
    private val main: Handler,
    private val retry: () -> Unit,
) {
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val gate = NetworkReturn()
    private var callback: ConnectivityManager.NetworkCallback? = null
    private val ask = Runnable { asked() }

    fun watch() {
        if (callback != null || connectivity == null) return
        gate.reset(connectivity.activeNetwork?.networkHandle)
        val watching =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    gate.available(network.networkHandle, nowMs())?.let {
                        main.postDelayed(ask, it)
                    }
                }

                override fun onLost(network: Network) = gate.lost(network.networkHandle)
            }
        if (runCatching { connectivity.registerDefaultNetworkCallback(watching, main) }.isSuccess) callback = watching
    }

    fun unwatch() {
        main.removeCallbacks(ask)
        val watching = callback ?: return
        callback = null
        runCatching { connectivity?.unregisterNetworkCallback(watching) }
    }

    private fun asked() {
        gate.asked(nowMs())
        if (callback != null) retry()
    }

    private fun nowMs(): Long = System.nanoTime() / NANOS_PER_MS
}
