// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.service.LINK_RETRY_FLOOR_MS
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * T1.376b (R3-5, SEC-SPEC-18, review T1.411 I-3): the in-flight guard of Home's "Try again". A [tap] hands one attempt
 * to [work] and refuses every further tap while that attempt runs and for [LINK_RETRY_FLOOR_MS] after it returned,
 * measured on the link's clock ([nanos], `System.nanoTime`) from the moment it returned. `retryNow()` starts its floor
 * inside the call, so the button is enabled again only after the link's floor has ended: a tap is never dropped by
 * the floor while the screen shows it as tried. However fast the button is tapped, at most one attempt is in flight.
 * The guard reads and writes no store; the attempt is the caller's.
 */
internal class TryAgain(
    private val work: Executor,
    private val nanos: () -> Long = System::nanoTime,
) {
    private val lock = Any()
    private var running = false
    private var floorEnd: Long? = null

    /** A tap was made and [forget] has not run since. */
    private var tapped = false

    /**
     * Main thread: true when [attempt] went to the worker; false while one runs or the floor of the last one has not
     * ended. [done] runs on the worker after the attempt, whatever it did (a throw counts as ended).
     */
    fun tap(
        attempt: () -> Unit,
        done: () -> Unit,
    ): Boolean {
        synchronized(lock) {
            if (busyNow()) return false
            running = true
            tapped = true
        }
        work.execute {
            runCatching(attempt)
            synchronized(lock) {
                running = false
                floorEnd = nanos() + TimeUnit.MILLISECONDS.toNanos(LINK_RETRY_FLOOR_MS)
            }
            done()
        }
        return true
    }

    /** True while an attempt runs or its floor has not ended: the button is disabled and shows its progress. */
    fun busy(): Boolean = synchronized(lock) { busyNow() }

    /**
     * Milliseconds until the floor of the last attempt ends, rounded UP (a redraw due at this time never finds the
     * floor still running with nothing left to wait for); 0 when idle or while the attempt still runs.
     */
    fun leftMs(): Long =
        synchronized(lock) {
            val end = floorEnd
            val left = if (running || end == null) 0 else (end - nanos()).coerceAtLeast(0)
            (left + NANOS_PER_MS - 1) / NANOS_PER_MS
        }

    /** The last tap's attempt and its floor ended and the link did not come up since ([forget]). */
    fun settled(): Boolean = synchronized(lock) { tapped && !busyNow() }

    /** The link came up: an earlier tap's result is no longer news. */
    fun forget() = synchronized(lock) { tapped = false }

    private fun busyNow(): Boolean {
        val end = floorEnd
        return running || (end != null && end - nanos() > 0)
    }

    companion object {
        /** The one guard of the process, so a recreated Home sees the attempt in flight and its floor. */
        val home: TryAgain by lazy {
            val worker =
                ThreadPoolExecutor(1, 1, IDLE_S, TimeUnit.SECONDS, LinkedBlockingQueue()).apply {
                    allowCoreThreadTimeOut(true)
                }
            TryAgain(worker)
        }
        private const val IDLE_S = 30L
        private const val NANOS_PER_MS = 1_000_000L
    }
}
