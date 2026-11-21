// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import app.hudcompanion.protocol.revoke.RevocationMarker
import app.hudcompanion.protocol.revoke.RevocationSignal
import java.time.Duration

/**
 * The SAT-PL-54/56 table: upgrade statuses and close codes to link states (`protocol/README.md` close-code and
 * status tables; T1.24 notes of 2026-10-04 to 2026-10-23), and the failure class each event names for the Hermes
 * row (T1.393, ARC-2). Pure: no clock, no hook; [LinkStates] applies it.
 */
public object LinkCodes {
    /** The minimum wait after close `4409` (`replaced`). */
    public val REPLACED_HOLD: Duration = Duration.ofSeconds(REPLACED_HOLD_SECONDS)

    public fun decide(event: LinkEvent): LinkDecision =
        when (event) {
            is LinkEvent.Refused -> upgrade(event)
            is LinkEvent.Closed -> close(event.code)
            is LinkEvent.Unreached -> NO_CONNECTION
            LinkEvent.Lost -> NO_CONNECTION
        }

    /**
     * The hop [event] names (T1.393), or null where the state alone speaks: a revocation, `401` / `4401`, `4400` and
     * `4410` (one reconnect at once, the row stays "Connecting…"). For an event with no server answer a [network]
     * other than validated wins: nothing reached the server. A class only labels the row; [decide] stays the same.
     */
    public fun hop(
        event: LinkEvent,
        network: LinkNetwork = LinkNetwork.VALIDATED,
    ): LinkHop? =
        when (event) {
            is LinkEvent.Refused -> upgradeHop(event)
            is LinkEvent.Closed -> closeHop(event.code)
            is LinkEvent.Unreached -> offline(network) ?: event.hop
            LinkEvent.Lost -> offline(network) ?: LinkHop.UNREACHABLE
        }

    private fun upgrade(event: LinkEvent.Refused): LinkDecision =
        when {
            event.signal == RevocationSignal.Revoked -> REVOKED
            event.signal == RevocationSignal.AccessDenied -> LinkDecision(LinkState.ACCESS_DENIED, Next.Backoff())
            event.status == HTTP_UNAUTHORIZED -> REENROL
            event.status in BUSY -> LinkDecision(LinkState.NO_CONNECTION, Next.Backoff(event.retryAfter))
            else -> NO_CONNECTION
        }

    private fun close(code: Int): LinkDecision =
        when {
            RevocationMarker.classifyClose(code) == RevocationSignal.Revoked -> REVOKED
            code == CLOSE_UNAUTHORIZED -> REENROL
            code == CLOSE_REPLACED -> LinkDecision(LinkState.CONNECTED_ELSEWHERE, Next.Backoff(REPLACED_HOLD))
            code == CLOSE_UNSUPPORTED_VERSION -> LinkDecision(LinkState.UPDATE_APP, Next.Stop)
            code == CLOSE_CERT_SUPERSEDED -> LinkDecision(null, Next.ReconnectNow)
            else -> NO_CONNECTION
        }

    private fun upgradeHop(event: LinkEvent.Refused): LinkHop? =
        when {
            event.signal == RevocationSignal.Revoked || event.status == HTTP_UNAUTHORIZED -> null
            event.signal == RevocationSignal.AccessDenied -> LinkHop.DENIED
            event.status in BUSY -> LinkHop.BUSY
            else -> LinkHop.UNREACHABLE
        }

    private fun closeHop(code: Int): LinkHop? =
        when {
            RevocationMarker.classifyClose(code) == RevocationSignal.Revoked || code in OWN_STATE -> null
            code == CLOSE_REPLACED -> LinkHop.ELSEWHERE
            else -> LinkHop.UNREACHABLE
        }

    private fun offline(network: LinkNetwork): LinkHop? =
        when (network) {
            LinkNetwork.VALIDATED -> null
            LinkNetwork.PORTAL -> LinkHop.PORTAL
            LinkNetwork.NONE -> LinkHop.NO_NETWORK
        }

    private val REVOKED = LinkDecision(LinkState.REVOKED, Next.Stop, revoked = true)
    private val REENROL = LinkDecision(LinkState.REENROL, Next.WaitForTap)
    private val NO_CONNECTION = LinkDecision(LinkState.NO_CONNECTION, Next.Backoff())
    private val BUSY = setOf(HTTP_TOO_MANY, HTTP_UNAVAILABLE)

    /** The closes whose own state (or reconnect) is the row: no hop class. */
    private val OWN_STATE = setOf(CLOSE_UNAUTHORIZED, CLOSE_UNSUPPORTED_VERSION, CLOSE_CERT_SUPERSEDED)

    private const val REPLACED_HOLD_SECONDS = 60L
    private const val HTTP_UNAUTHORIZED = 401
    private const val HTTP_TOO_MANY = 429
    private const val HTTP_UNAVAILABLE = 503
    private const val CLOSE_UNSUPPORTED_VERSION = 4400
    private const val CLOSE_UNAUTHORIZED = 4401
    private const val CLOSE_REPLACED = 4409
    private const val CLOSE_CERT_SUPERSEDED = 4410
}
