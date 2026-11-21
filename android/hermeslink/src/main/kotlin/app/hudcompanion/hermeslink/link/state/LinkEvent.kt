// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import app.hudcompanion.protocol.revoke.RevocationSignal
import java.time.Duration

/**
 * One way a link attempt or an open link ended. Pure (no OkHttp type); build an upgrade answer only through
 * [LinkEvents], the OkHttp adapter in its own file.
 */
public sealed interface LinkEvent {
    /** The upgrade failed with HTTP [status]; [signal] is the T1.24d reading, [retryAfter] the clamped header. */
    @ConsistentCopyVisibility
    public data class Refused internal constructor(
        public val status: Int,
        public val signal: RevocationSignal,
        public val retryAfter: Duration?,
    ) : LinkEvent

    /** The server closed the open link with [code]. */
    public data class Closed(
        public val code: Int,
    ) : LinkEvent

    /**
     * No HTTP status at all and no named hop: network loss, a reset, a timeout, a handshake failure that is not about
     * the server's certificate, or a connection closed before any status (the edge's `444` for a revoked certificate,
     * RN2). Never a revocation signal.
     */
    public data object Lost : LinkEvent

    /**
     * No HTTP status, and the cause names the hop (T1.393): [hop] is [LinkHop.DNS] (unknown host) or
     * [LinkHop.UNVERIFIED] (a server certificate or pin the stored trust does not cover). Built only by
     * [LinkEvents.failure]; decided exactly like [Lost] (backoff), never a revocation signal, never a wipe.
     */
    @ConsistentCopyVisibility
    public data class Unreached internal constructor(
        public val hop: LinkHop,
    ) : LinkEvent
}
