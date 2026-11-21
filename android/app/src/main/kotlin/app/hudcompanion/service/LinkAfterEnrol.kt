// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.enroll.EnrolScreenState

/**
 * T1.345 (operator 2026-11-03, `design/always-on-link.md` section 8): the link is ON by default after a successful
 * phone enrolment. When the attempt [ended] as a stored enrolment, the wish is set and true comes back, so the service
 * opens the link without a visit to the Settings `Link` switch; any other end (failed, not usable, new link needed,
 * still waiting) leaves the wish as the user set it. The switch in Settings turns the link off and on again; an
 * explicit off stays off because everything else that starts the link (sticky restart, boot, presence) only reads the
 * wish.
 */
internal fun linkOnAfterEnrol(
    ended: EnrolScreenState,
    wish: LinkWishStore,
): Boolean {
    if (ended !is EnrolScreenState.Success) return false
    wish.wanted = true
    return true
}
