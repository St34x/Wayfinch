// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.DeviceKeys
import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolRequest
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import kotlin.coroutines.cancellation.CancellationException

/** The two client calls of an attempt ([EnrolClient] in the app); the seam lets a test throw from either. */
internal interface EnrolPort {
    fun prepare(
        payload: EnrolmentPayload.Parsed,
        key: EnrolmentKey,
    ): EnrolRequest.Ready?

    fun send(
        payload: EnrolmentPayload.Parsed,
        request: EnrolRequest.Ready,
    ): EnrolOutcome

    /** Clears a stop of an earlier attempt (T1.389, [EnrolClient.arm]); a fake port has none. */
    fun arm() = Unit

    /** Stops the running send (T1.389, [EnrolClient.cancel]); a fake port has none. */
    fun cancel() = Unit
}

private class ClientPort(
    private val client: EnrolClient,
) : EnrolPort {
    override fun prepare(
        payload: EnrolmentPayload.Parsed,
        key: EnrolmentKey,
    ): EnrolRequest.Ready? = client.prepare(payload, key)

    override fun send(
        payload: EnrolmentPayload.Parsed,
        request: EnrolRequest.Ready,
    ): EnrolOutcome = client.send(payload, request)

    override fun arm() = client.arm()

    override fun cancel() = client.cancel()
}

/**
 * One enrolment attempt end to end (T1.23e): `prepare`, the in-flight [marker] written, `send` once, the result
 * handling over [stores], the marker cleared; and the start-up marker check, so a process kill during the wait gives
 * the failed state at the next start without a resend, the old identity untouched (T1.376a). A marker write that
 * fails sends nothing (the code is not
 * spent). [startupCheck] never creates a key and never sends. A `prepare` or `send` that throws ([caught]: type name
 * logged, never the message) gives [EnrolResult.Failed], the pending alias abandoned and no resend; a
 * `CancellationException` is rethrown: from `prepare` or the marker write after the pending alias is abandoned
 * (nothing sent; T1.23n item 2), from
 * `send` with the marker left for the next start. Every [marker] call is under [caught]: a write that throws counts as
 * a failed write, a clear that throws as a failed clear (the result stands, the marker stays).
 */
internal class EnrolAttempt(
    private val client: EnrolPort,
    private val stores: EnrolStores,
    private val marker: EnrolMarker,
    private val log: EnrolAnswerLog,
) {
    constructor(
        client: EnrolClient,
        stores: EnrolStores,
        marker: EnrolMarker,
        log: EnrolAnswerLog,
    ) : this(ClientPort(client), stores, marker, log)

    private val handler = EnrolResultHandler(stores, log)
    private val gate = marker.gate

    /**
     * The stops of this attempt's sends (T1.389, ARC-7, E97 "Codes don't match"; `EnrolEntry.cancel`): `stop(alias)`
     * from any thread cancels a send that runs (socket closed), and one that has not started yet sends nothing; both
     * give [EnrolResult.Cancelled] with the pending alias abandoned and the marker cleared. A stop for another alias
     * than the running attempt's touches no send. An answer that has already arrived is handled as usual (a stored
     * identity is never undone).
     */
    val stops = AttemptStops(client)

    /**
     * Runs the attempt for [key], which the caller made after the user's tap; blocks: off the main thread. Under
     * the [gate] lock: a run before any start-up check in the process runs that check first, so an old marker is
     * handled before this attempt writes its own; no check runs while this attempt does. A first check that throws
     * (a cancellation) abandons the pending alias of [key], sends nothing and is rethrown; the next call checks
     * again (QA T1.23n F2). Two runs at once wait on each other for a whole attempt: the screen starts one. Whether
     * the attempt was cancelled is read from its own state, never from `Thread.isInterrupted()` after this returns
     * (the flag [caught] restores may be consumed by a later preference commit; T1.23n item 3). A marker still on
     * disk before the write (kept by an earlier run of this process: a failed wipe, or a success whose clear failed)
     * is handled by the same full check first, never by a bare `abandonAfterRestart` (its token wipe would destroy
     * the live token; QA T1.23n-s1 F2); an unreadable marker the same way. If one is still there afterwards, the
     * pending alias is abandoned and nothing is sent ([EnrolResult.Failed]; SEC r2 S-1). A cancellation at the
     * marker reads or that check abandons the pending alias and is rethrown (QA T1.23n-s1 F1).
     */
    fun run(
        payload: EnrolmentPayload.Parsed,
        key: EnrolmentKey,
    ): EnrolResult =
        gate.guarded({ checkBefore(key) }) {
            val absent = { caught(log, "marker_read") { marker.read() }.let { it.isSuccess && it.getOrNull() == null } }
            val kept =
                try {
                    !absent() && checkBefore(key).let { !absent() }
                } catch (e: CancellationException) {
                    handler.abandon(key.alias)
                    throw e
                }
            if (kept) {
                log.code("enrol_marker kept not sent")
                failed(key)
            } else {
                stops.running(key.alias) { attempt(payload, key) }
            }
        }

    private fun checkBefore(key: EnrolmentKey) {
        var done = false
        try {
            check()
            done = true
        } finally {
            if (!done) handler.abandon(key.alias)
        }
    }

    private fun attempt(
        payload: EnrolmentPayload.Parsed,
        key: EnrolmentKey,
    ): EnrolResult {
        val prepared = prepared(payload, key)
        val request = prepared.getOrNull()
        if (request == null || !markerWritten(key)) {
            if (request != null) log.code("enrol_marker write failed")
            handler.abandon(key.alias)
            return if (prepared.isFailure) EnrolResult.Failed else EnrolResult.NotUsable
        }
        val outcome =
            if (stops.stopped(key.alias)) {
                EnrolOutcome.Cancelled
            } else {
                caught(log, "send") { client.send(payload, request) }.getOrNull()
            }
        val result = if (outcome == null) failed(key) else handler.handle(payload, key, outcome)
        clearMarker()
        return result
    }

    /**
     * The start-up marker check: null when no marker. Its body runs at most once per process ([EnrolStartupGate]):
     * every later call, and every call after a [run] (which runs the check first), gives null at once without
     * reading or writing any store or taking the lock (the first call has handled any marker). Blocks: off the main
     * thread. Only before any check has returned can it wait: for a concurrent first check, or for a whole [run] that
     * holds the lock (its send, up to `EnrolClient.ENROL_WAIT`); a marker it finds is always a past attempt's. A
     * check that throws counts as not run (the next call checks again). First, a re-enrolment swap a kill
     * interrupted is resumed (T1.376a, [EnrolResultHandler.resumeSwap]): finished when committed, dropped when not.
     * A marker whose alias is the installed, non-null [DeviceKeys.activeAlias] is a
     * success killed before the marker was cleared ([EnrolResult.Stored] with [UNKNOWN_DEVICE_ID]: the device id is
     * not kept across a restart). Any other marker, a null `activeAlias()` included (null is not "never enrolled"; a
     * read that throws counts as null), is the failed state: `abandon(marker alias)`, which keeps an alias it cannot
     * read or a committed swap names. The current token, trust and key are never wiped here (T1.376a R3-1): an
     * attempt writes nothing of the current identity before its swap commit, so a kill during the wait leaves the
     * old identity usable. A marker read that throws fails closed the same way (nothing to abandon; never read as
     * "no marker"). `activeAlias()` is read again on every call; nothing caches a null.
     */
    fun startupCheck(): EnrolResult? = gate.once { check() }

    private fun check(): EnrolResult? {
        handler.resumeSwap()
        val read = caught(log, "marker_read") { marker.read() }
        val alias = read.getOrNull()
        if (read.isSuccess && alias == null) return null
        val stored = alias != null && alias == activeAlias()
        if (!stored) handler.abandonAfterRestart(alias)
        val result = if (stored) EnrolResult.Stored(UNKNOWN_DEVICE_ID) else EnrolResult.Failed
        log.code("enrol_startup outcome=${result.javaClass.simpleName}")
        clearMarker()
        return result
    }

    /** `prepare` under [caught]; a cancellation abandons the pending alias (no marker yet), then is rethrown. */
    private fun prepared(
        payload: EnrolmentPayload.Parsed,
        key: EnrolmentKey,
    ): Result<EnrolRequest.Ready?> =
        try {
            caught(log, "prepare") { client.prepare(payload, key) }
        } catch (e: CancellationException) {
            handler.abandon(key.alias)
            throw e
        }

    /** The marker write under [caught]; a cancellation abandons the pending alias (nothing sent), then is rethrown. */
    private fun markerWritten(key: EnrolmentKey): Boolean =
        try {
            caught(log, "marker_write") { marker.write(key.alias) }.getOrDefault(false)
        } catch (e: CancellationException) {
            handler.abandon(key.alias)
            throw e
        }

    private fun activeAlias(): String? = caught(log, "active_alias") { stores.keys.activeAlias() }.getOrNull()

    private fun failed(key: EnrolmentKey): EnrolResult {
        handler.abandon(key.alias)
        log.code("enrol_result outcome=${EnrolResult.Failed.javaClass.simpleName}")
        return EnrolResult.Failed
    }

    private fun clearMarker() {
        val cleared = caught(log, "marker_clear") { marker.clear() }.getOrDefault(false)
        if (!cleared) log.code("enrol_marker clear failed")
    }

    companion object {
        /** The device id of a [EnrolResult.Stored] the start-up check gives: the server's id is not kept. */
        const val UNKNOWN_DEVICE_ID: String = ""
    }
}

/**
 * The run-once of [EnrolAttempt.startupCheck] and the lock the check shares with [EnrolAttempt.run] (T1.23n item 6):
 * a second check during an attempt would read that attempt's marker as a killed one and abandon a live enrolment.
 * The gate counts as checked only once a check has returned: a check that throws (a cancellation, an `Error`) has
 * handled nothing, so the next call checks again (T1.23n r1 REV S2, QA F1). The app uses [PROCESS] (one per
 * process); a test builds one per simulated process start.
 */
internal class EnrolStartupGate {
    private val lock = Any()

    @Volatile
    private var checked = false

    /** [check] if no check has returned yet, then [body]; both under the lock, so two bodies never overlap. */
    fun <T> guarded(
        check: () -> Unit,
        body: () -> T,
    ): T =
        synchronized(lock) {
            if (!checked) {
                check()
                checked = true
            }
            body()
        }

    /**
     * [check]'s result for the first check that returns, null for every later call. Once a check has returned, a
     * call gives null at once without the lock, so it never waits for a [guarded] body (REV S1); before that it
     * waits for the lock, which a [guarded] body that runs the first check holds for its whole body.
     */
    fun once(check: () -> EnrolResult?): EnrolResult? {
        if (checked) return null
        return synchronized(lock) {
            if (checked) null else check().also { checked = true }
        }
    }

    companion object {
        /** The gate of this process. */
        val PROCESS: EnrolStartupGate = EnrolStartupGate()
    }
}
