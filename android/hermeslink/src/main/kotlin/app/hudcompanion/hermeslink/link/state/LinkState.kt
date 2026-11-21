// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import java.time.Duration

/** What the link shows after a refused upgrade, a close or a lost connection (T1.24e). */
public enum class LinkState {
    /** Not connected; the start state. Network loss, `1001`, `1008`, `1009`, `1011`, `1013`, `429`, `503`. */
    NO_CONNECTION,

    /** An unmarked `403`: shown where "No connection" would be; backoff, nothing wiped. */
    ACCESS_DENIED,

    /** `401` or close `4401`: one "Try again" per tap, no automatic reconnect, nothing wiped. */
    REENROL,

    /** Close `4409`: a newer connection took over; no reconnect for at least 60 s. */
    CONNECTED_ELSEWHERE,

    /** Close `4400`: the server does not support this app's protocol version; no reconnect. */
    UPDATE_APP,

    /** Close `4403` or a marked `403`: the revocation sequence ran; no reconnect, nothing after it is taken. */
    REVOKED,
}

/** What the link does after one [LinkEvent]. */
public sealed interface Next {
    /** No reconnect. */
    public data object Stop : Next

    /** No automatic reconnect; [LinkStates.tryAgain] grants one attempt per tap. */
    public data object WaitForTap : Next

    /** One reconnect at once on the stored certificate, outside the backoff (close `4410`). */
    public data object ReconnectNow : Next

    /** The next backoff step (T1.24f), and no reconnect before [atLeast] has passed when it is set. */
    public data class Backoff(
        public val atLeast: Duration? = null,
    ) : Next
}

/**
 * The link's answer to one event: the new [state] (null: unchanged), what to do [next], and whether it is the
 * revocation signal ([revoked] is true only for the classifier's `Revoked`, never for `AccessDenied`).
 */
public data class LinkDecision(
    public val state: LinkState?,
    public val next: Next,
    public val revoked: Boolean = false,
)
