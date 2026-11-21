// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState

/** The word of Home's one read-only status line (T1.345, T1.375): `Link: up / reconnecting / down / off / stopped`. */
internal enum class LinkWord { UP, RECONNECTING, DOWN, OFF, STOPPED }

/**
 * Maps the stored wish, whether the app has a link at all and the link's status to the status word (rule L6: the word
 * tells the truth). `OFF` is the Home-only word for a cleared wish ([LinkWish]); the link's own states stay as they
 * are. `STOPPED`: the wish is on but the link is not started (its service does not run), so nothing tries by itself.
 * A started link that retries by itself is `RECONNECTING`; one that waits for the user, was refused by the planner or
 * is refused for good (re-enrol, update, elsewhere, revoked, a store fault, no link) is `DOWN`.
 */
internal fun linkWord(
    wanted: Boolean,
    available: Boolean,
    status: LinkStatus,
): LinkWord =
    when {
        !wanted -> LinkWord.OFF
        !available || status.fault != null -> LinkWord.DOWN
        status.connected -> LinkWord.UP
        !status.started && status.state != LinkState.REVOKED -> LinkWord.STOPPED
        status.retriesByItself() -> LinkWord.RECONNECTING
        else -> LinkWord.DOWN
    }

/** A started link in one of these states with no refused plan arms its next attempt itself. */
private fun LinkStatus.retriesByItself(): Boolean = refused == null && state in RETRYING

private val RETRYING = setOf(LinkState.NO_CONNECTION, LinkState.ACCESS_DENIED)
