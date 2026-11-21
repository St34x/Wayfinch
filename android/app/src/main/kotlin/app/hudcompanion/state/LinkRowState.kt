// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkHop
import app.hudcompanion.hermeslink.link.state.LinkState
import java.time.Duration

/** The card word of every row that is neither up, connecting, refused nor off. */
private const val NOT_CONNECTED = "app_home_link_not_connected"

/** The second line of the rows that retry by themselves on the backoff. */
private const val NEXT_TRY = "app_link_row_next_try"

/** The second line of the rows that wait for the system's network. */
private const val WAITS_NETWORK = "app_link_row_waits_network"

/**
 * One state of the Hermes row (`20-flows-link.md` section 3, T1.381a, T1.393): its [id] (`HR-*`), the Home card's
 * state line [word] (`10-phone-screens.md` section 7) and the row's [line1] and optional [line2]. Every value is a
 * string resource key; no raw close code, status or enum name of the link reaches the screen (rule L9).
 */
internal enum class LinkRowState(
    val id: String,
    val word: String,
    val line1: String,
    val line2: String?,
) {
    /** `welcome` received; [line1] takes the host. */
    UP("HR-up", "app_home_link_connected", "app_link_row_connected", null),

    /** A started link with no connection that arms its next attempt itself (rule L6: the only "Connecting…"). */
    CONNECTING("HR-connecting", "app_home_link_connecting", "app_link_row_connecting", null),

    /** No validated default network (E13, UX-LINK-34): no attempt until it returns. */
    NO_NETWORK("HR-no-network", NOT_CONNECTED, "app_link_row_no_network", WAITS_NETWORK),

    /** The network needs a sign-in page (E85). */
    PORTAL("HR-portal", NOT_CONNECTED, "app_link_row_portal", WAITS_NETWORK),

    /** The host does not resolve on a validated network (E12, UX-LINK-36). */
    DNS("HR-dns", NOT_CONNECTED, "app_link_row_dns", NEXT_TRY),

    /** Refused, timeout, EOF, `444`, other closes, no `welcome`, the 1st and 2nd unmarked `403` (E09, E15, E03). */
    UNREACHABLE("HR-unreachable", NOT_CONNECTED, "app_link_row_unreachable", NEXT_TRY),

    /** `429` / `503` (E10): the next try after Retry-After. */
    BUSY("HR-busy", NOT_CONNECTED, "app_link_row_busy", NEXT_TRY),

    /** The server's certificate is not covered by the stored trust (E11, UX-LINK-39): no row offers to trust it. */
    UNVERIFIED("HR-unverified", NOT_CONNECTED, "app_link_row_unverified", NEXT_TRY),

    /** Close `4409`: another session holds the link; retries after the 60 s hold, never "down" (UX-LINK-31). */
    ELSEWHERE("HR-elsewhere", NOT_CONNECTED, "app_link_row_elsewhere", NEXT_TRY),

    /** `401`/`4401` (waits for a tap) or the 3rd unmarked `403` in a row (UX-LINK-30): the lapsed state. */
    REFUSED("HR-refused", "app_home_link_not_accepted", "app_link_row_refused", "app_link_row_tap_retry"),

    /** Close `4400`: the server needs a newer app; no attempt. */
    UPDATE("HR-update", NOT_CONNECTED, "app_link_row_update", null),

    /** A store fault or a refused plan (E18, ARC-8, UX-LINK-43): never "Connecting…", also while a wait is armed. */
    FAULT("HR-fault", NOT_CONNECTED, "app_link_row_fault", null),

    /** The link wish is off (AS-20, rule L8): no network contact. */
    STOPPED("HR-stopped", "app_home_link_off", "app_link_row_off", null),

    /** The wish is on but the service or the link is not running (AS-21, CODE-DIFF 39): nothing tries by itself. */
    NOT_RUNNING("HR-not-running", "app_home_link_stopped", "app_link_row_stopped", null),

    /** Not enrolled, revoked or no stored link (E53): the app routes to enrolment; the switch needs an enrolment. */
    NOT_ENROLLED("HR-not-enrolled", NOT_CONNECTED, "app_link_switch_needs_enrolment", null),
}

/**
 * Maps the enrolment, the stored link [wish], whether the link service runs and the link's [status] to the row
 * state. First match wins: no enrolment (or a revoke the link learned first), wish off, no service, a fault or
 * refused plan, a live connection, a link that is not started, then the link state and its failure class
 * (T1.393). A stale [status] of a service that does not run never shows a link state.
 */
internal fun linkRowState(
    enrol: EnrolState,
    wish: Boolean,
    serviceRunning: Boolean,
    status: LinkStatus,
): LinkRowState =
    when {
        enrol != EnrolState.ENROLLED || status.state == LinkState.REVOKED -> LinkRowState.NOT_ENROLLED
        !wish -> LinkRowState.STOPPED
        !serviceRunning -> LinkRowState.NOT_RUNNING
        status.isError -> LinkRowState.FAULT
        status.connected -> LinkRowState.UP
        !status.started -> LinkRowState.NOT_RUNNING
        else -> byState(status)
    }

/** How long a link is down before an unreachable or DNS row replaces "Connecting…" (HR-connecting, E09). */
internal val HOP_AFTER: Duration = Duration.ofSeconds(HOP_AFTER_S)

private const val HOP_AFTER_S = 30L

/**
 * [this] row as shown after the link has been down for [downFor] (HR-connecting: "link down < 30 s"): within
 * [HOP_AFTER] an unreachable or DNS row still reads "Connecting…", so a short server restart shows no hop
 * (UX-LINK-36, UX-LINK-37). Every other row shows at once. The screen measures [downFor] (T1.383a).
 */
internal fun LinkRowState.settled(downFor: Duration): LinkRowState =
    if (this in SETTLING && downFor < HOP_AFTER) LinkRowState.CONNECTING else this

private val SETTLING = setOf(LinkRowState.UNREACHABLE, LinkRowState.DNS)

private fun byState(status: LinkStatus): LinkRowState =
    when (status.state) {
        LinkState.NO_CONNECTION -> byHop(status.hop)
        LinkState.ACCESS_DENIED -> if (status.refusedByDenials) LinkRowState.REFUSED else LinkRowState.UNREACHABLE
        LinkState.REENROL -> LinkRowState.REFUSED
        LinkState.CONNECTED_ELSEWHERE -> LinkRowState.ELSEWHERE
        LinkState.UPDATE_APP -> LinkRowState.UPDATE
        LinkState.REVOKED -> LinkRowState.NOT_ENROLLED
    }

/** The row of a started link with no connection: its failure class, or "Connecting…" before any failure. */
private fun byHop(hop: LinkHop?): LinkRowState =
    when (hop) {
        null -> LinkRowState.CONNECTING
        LinkHop.NO_NETWORK -> LinkRowState.NO_NETWORK
        LinkHop.PORTAL -> LinkRowState.PORTAL
        LinkHop.DNS -> LinkRowState.DNS
        LinkHop.UNVERIFIED -> LinkRowState.UNVERIFIED
        LinkHop.BUSY -> LinkRowState.BUSY
        LinkHop.ELSEWHERE -> LinkRowState.ELSEWHERE
        LinkHop.UNREACHABLE, LinkHop.DENIED -> LinkRowState.UNREACHABLE
    }
