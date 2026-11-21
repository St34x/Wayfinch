// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

/**
 * Which hop of the link is broken after a failed attempt (ARC-2 of `30-event-matrix.md`, T1.393): the class the
 * Hermes row names. A class is a word for the screen only: none of them is a revocation signal and none wipes
 * anything (INV-2, UX-LINK-27); [LinkCodes.decide] alone decides what the link does.
 */
public enum class LinkHop {
    /** No validated default network: nothing reached the server (E13). */
    NO_NETWORK,

    /** The network needs a sign-in page (captive portal, E85). */
    PORTAL,

    /** The server's host does not resolve on a validated network (E12). */
    DNS,

    /** Connect refused, timeout, reset, EOF, the edge's silent `444`, other closes, no `welcome` in time (E09, E15). */
    UNREACHABLE,

    /** The TLS handshake failed: the server's certificate is not covered by the stored trust or pin (E11). */
    UNVERIFIED,

    /** `429` / `503`: the server asked to wait (E10). */
    BUSY,

    /** Close `4409`: another session of this phone holds the link (E06). */
    ELSEWHERE,

    /** An unmarked `403` (E03); `LinkStatus.deniedInRow` counts the run. */
    DENIED,
}

/** The phone's default network as the system reports it (ARC-2): the link reads it, the service feeds it (T1.374). */
public enum class LinkNetwork {
    /** A default network the system validated. */
    VALIDATED,

    /** A default network behind a sign-in page. */
    PORTAL,

    /** No default network at all. */
    NONE,
}
