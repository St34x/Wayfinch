// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text.link

/**
 * Spec B-06 (T1.450): the deadline of the notification set-up writes (CCCD on `N`, then on `A`). The driver queues
 * them during discovery and writes one at a time; each write has [LinkStep.CCCD] to be answered. A write the arm
 * refuses fails the attempt at the next [LinkWatch.check], and a later queued write does not hide that refusal.
 * [active] says whether a link is being set up or up (no deadline otherwise). Not thread-safe: one caller thread.
 */
public class CccdWatch(
    private val clock: () -> Long,
    private val active: () -> Boolean,
) {
    /** When the pending write went out (null = none pending) and whether an arm refused one. */
    private var since: Long? = null
    private var failed = false

    /** A CCCD write went out: its own deadline starts now. */
    public fun written() {
        if (active() && !failed) since = clock()
    }

    /** The arm answered the pending write: [ok] = written; a refusal is due at once. */
    public fun done(ok: Boolean) {
        if (since == null || failed) return
        failed = !ok
        since = if (ok) null else clock() - LinkStep.CCCD.limitMs
    }

    /** When the pending write runs out of time; null = none pending. */
    public fun dueAt(): Long? = since?.let { it + LinkStep.CCCD.limitMs }

    /** True when the pending write is answered too late or was refused. */
    public fun overdue(now: Long): Boolean = dueAt()?.let { now >= it } ?: false

    /** The link went down or starts again: nothing pending, no refusal kept. */
    public fun clear() {
        since = null
        failed = false
    }
}
