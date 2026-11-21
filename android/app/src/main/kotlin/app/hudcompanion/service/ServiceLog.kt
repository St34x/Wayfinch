// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.hermeslink.link.state.LinkState

/** The four events [LinkService] writes to the app's log ring (T1.377b); the names are those of the ring's kinds. */
internal enum class RingKind { SERVICE_START, SERVICE_STOP, LINK_UP, LINK_DOWN }

/** Where a ring line goes: the variant's ring file (debug) or nowhere (release, until the ring moves to main). */
internal fun interface RingSink {
    fun write(
        kind: RingKind,
        code: Int,
        timeMillis: Long,
    )
}

/**
 * What started the service; the ordinal is the number of the `SERVICE_START` line: a link start, an enrolment hold, the
 * system's restart, or the app's Stop reaching a service that was not running.
 */
internal enum class StartCode { LINK, ENROL, RESTART, STOP }

/**
 * Why the service ended; the ordinal is the number of the `SERVICE_STOP` line: [SYSTEM] (the platform destroyed it,
 * nothing of ours asked), [IDLE] (nothing runs any more), [STOP] (the app's Stop), [REFUSED] (the platform refused the
 * foreground state), [ENDED] (the session cannot run: revoked, no enrolled link).
 */
internal enum class StopCode { SYSTEM, IDLE, STOP, REFUSED, ENDED }

/** The server link came up ([up]: the `welcome` arrived) or dropped; [state] is the link's state after the change. */
internal data class LinkChange(
    val up: Boolean,
    val state: LinkState,
)

/**
 * The writer of the service and link ring lines (T1.377b, R4-5): a kind and a number from the closed enums above, the
 * time the event happened, and nothing else, so no host, device id, token, fingerprint, code or text can enter a line.
 * [later] runs the write off the caller's thread (the service's worker); a sink that fails never reaches the caller.
 */
internal class ServiceLog(
    private val sink: RingSink,
    private val clock: () -> Long = System::currentTimeMillis,
    private val later: (Runnable) -> Unit = Runnable::run,
) {
    fun serviceStart(code: StartCode) = write(RingKind.SERVICE_START, code.ordinal)

    fun serviceStop(code: StopCode) = write(RingKind.SERVICE_STOP, code.ordinal)

    fun link(change: LinkChange) = write(if (change.up) RingKind.LINK_UP else RingKind.LINK_DOWN, change.state.ordinal)

    private fun write(
        kind: RingKind,
        code: Int,
    ) {
        val at = clock()
        later(Runnable { runCatching { sink.write(kind, code, at) } })
    }
}
