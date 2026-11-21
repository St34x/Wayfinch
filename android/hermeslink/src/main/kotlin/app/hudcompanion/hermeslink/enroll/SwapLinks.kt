// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import java.util.concurrent.CopyOnWriteArrayList

/**
 * The link side of an identity swap (T1.376a, SEC-SPEC-02, S3 B1 point 3). [stopOld] runs after the commit point and
 * the current writes, before `install` retires the old key: the link owner stops and drops the link built from the
 * old key (its timers die with its epoch, its session is closed). [startNew] runs after the swap ended `SWAPPED`: a
 * session that wants a link asks the owner again and gets one built from the new key. A stop hook that throws fails
 * the swap step (the old key is not retired; the swap finishes at the next start, before any link exists); a start
 * hook that throws is skipped (the next ask builds the new link anyway).
 */
internal class SwapLinks {
    private val stops = CopyOnWriteArrayList<() -> Unit>()
    private val starts = CopyOnWriteArrayList<() -> Unit>()

    fun onStop(action: () -> Unit) {
        stops += action
    }

    fun onStarted(action: () -> Unit) {
        starts += action
    }

    fun stopOld() = stops.forEach { it() }

    fun startNew() = starts.forEach { runCatching(it) }
}
