// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text.link

/**
 * Spec B-11: the wait for the device-info reply (0x09, battery and firmware versions) after each request, [limitMs]
 * long. An unanswered request is told once ([overdue] true, then nothing is due): it is logged and the next poll comes
 * per K-11; the link goes on. Not thread-safe: the owner's lock.
 */
public class ReplyWait(
    private val clock: () -> Long,
    private val limitMs: Long,
) {
    private var dueAt: Long? = null

    public fun asked() {
        dueAt = clock() + limitMs
    }

    public fun answered() {
        dueAt = null
    }

    /** True once when the reply is overdue at [now]; the wait then ends. */
    public fun overdue(now: Long): Boolean {
        val late = dueAt?.let { now >= it } ?: false
        if (late) dueAt = null
        return late
    }
}
