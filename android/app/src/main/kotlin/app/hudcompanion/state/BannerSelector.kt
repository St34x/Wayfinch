// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

/** The banner slot changes its text at most once per this long, a revoke hide apart (7.1, rule L7, UX-PHONE-12). */
internal const val BANNER_DEBOUNCE_MS = 5_000L

/** The offline banner shows only after its condition held this long without a break (rule L2). */
internal const val BANNER_DELAY_MS = 30_000L

/**
 * The Home banner kinds of `10-phone-screens.md` 7.1, declared in priority order: the first has the highest priority
 * (`ordinal` is the table's "Prio" minus 2). Prio 1 (revoked) is no kind: the app routes to the enrolment screen.
 */
internal enum class BannerKind {
    /** Prio 2: `REENROL` (401/4401) or `ACCESS_DENIED` (unmarked 403), incl. a certificate that expired. */
    LAPSED,

    /** Prio 3: close 4400. */
    UPDATE,

    /** Prio 4: the link wish is off. */
    STOPPED,

    /** Prio 5: wish on, the service does not run. */
    NOT_RUNNING,

    /** Prio 6: option E, 10 failed attempts over 30 min. */
    LONG_OUTAGE,

    /** Prio 7: reconnecting or down for over [BANNER_DELAY_MS]. */
    OFFLINE,

    /** Prio 8: wish on and notifications disabled. */
    NOTIFICATIONS_HIDDEN,
}

/**
 * What the selector reads, all raw and current (the callers derive them; the selector owns the time rules).
 *
 * @property row the Hermes row state ([LinkRowState.NOT_ENROLLED] covers revoked and never enrolled: no banner).
 * @property longOutage the long-outage rule is met (prio 6, wish on); [serverOff] the link is down or reconnecting
 *   (prio 7, shown after [BANNER_DELAY_MS]); [notificationsHidden] wish on and the status notification is disabled
 *   (prio 8).
 */
internal data class BannerFacts(
    val row: LinkRowState,
    val longOutage: Boolean,
    val serverOff: Boolean,
    val notificationsHidden: Boolean,
)

/**
 * Picks the one Home banner (T1.381c; rule L7, UX-PHONE-11, UX-PHONE-12). Call [select] on every fact change and on
 * every tick; [clock] gives milliseconds on any monotonic base. Rules:
 * - at most one banner, the highest [BannerKind] whose condition holds;
 * - the output (banner or empty) changes at most once per [BANNER_DEBOUNCE_MS], counting every kind of change: a
 *   banner appearing, a higher one replacing the shown one, a lower one replacing a cleared one, the slot going
 *   empty. A change due earlier waits for the gap and then takes the state of that moment, so a flap inside the gap
 *   shows nothing; the first change, and a change [BANNER_DEBOUNCE_MS] or more after the previous one, is made at
 *   once. The one exception is the revoke hide below;
 * - [BannerKind.OFFLINE] needs its condition for [BANNER_DELAY_MS] without a break, counted
 *   from the first call that sees it (also while another banner is shown);
 * - [LinkRowState.NOT_ENROLLED] (revoked) makes no banner due and restarts the delay. A banner already shown is
 *   hidden in the same call, without waiting for the gap (operator decision 2026-11-07: revoked never yields a
 *   banner). The hide counts as a change, so the next banner after a re-enrolment waits [BANNER_DEBOUNCE_MS] for it.
 */
internal class BannerSelector(
    private val clock: () -> Long,
) {
    private var shown: BannerKind? = null
    private var changedAt: Long? = null
    private var offlineSince: Long? = null

    /** The banner to show now, or null. */
    fun select(facts: BannerFacts): BannerKind? {
        val now = clock()
        val enrolled = facts.row != LinkRowState.NOT_ENROLLED
        offlineSince = since(offlineSince, facts.serverOff && enrolled, now)
        val want = if (enrolled) due(facts, now) else null
        if (want != shown && (gapPassed(now) || !enrolled)) {
            shown = want
            changedAt = now
        }
        return shown
    }

    private fun gapPassed(now: Long): Boolean = changedAt?.let { now - it >= BANNER_DEBOUNCE_MS } ?: true

    private fun due(
        facts: BannerFacts,
        now: Long,
    ): BannerKind? =
        listOfNotNull(
            byRow(facts.row),
            BannerKind.LONG_OUTAGE.takeIf { facts.longOutage },
            BannerKind.OFFLINE.takeIf { delayed(offlineSince, now) },
            BannerKind.NOTIFICATIONS_HIDDEN.takeIf { facts.notificationsHidden },
        ).minOrNull()
}

private fun since(
    start: Long?,
    holds: Boolean,
    now: Long,
): Long? = if (holds) start ?: now else null

private fun delayed(
    start: Long?,
    now: Long,
): Boolean = start != null && now - start >= BANNER_DELAY_MS

private fun byRow(row: LinkRowState): BannerKind? =
    when (row) {
        LinkRowState.REFUSED -> BannerKind.LAPSED
        LinkRowState.UPDATE -> BannerKind.UPDATE
        LinkRowState.STOPPED -> BannerKind.STOPPED
        LinkRowState.NOT_RUNNING -> BannerKind.NOT_RUNNING
        else -> null
    }
