// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.state.EnrolRead
import app.hudcompanion.state.EnrolState
import app.hudcompanion.state.enrolState

/**
 * Where the launch router (PS-00, T1.382a) sends the user: one screen per [EnrolState]. The two enrolment routes open
 * the same enrolment screen today; the revoked reason card and the first-run line arrive with T1.382c and T1.388a,
 * which tell the routes apart by the stores (the router passes nothing in the intent: the enrolment screen is exported
 * and reads its intent's data only).
 */
internal enum class Route {
    /** Not enrolled, no revoked flag: PS-10 first-run variant. */
    ENROL_FIRST_RUN,

    /** The revoked flag is set: PS-10 revoked variant. */
    ENROL_REVOKED,

    /** Enrolled: PS-21 Home, the shell's Home tab (the build's `router_home_screen`). */
    HOME,

    /** The stores could not be read: PS-17 F6, never the paste input. */
    STORAGE_ERROR,
}

/** What the router decides and reads; the screens that act on it are `RouterActivity` and its targets. */
internal object Router {
    /** PS-00 Hold: the system splash waits for the stores at most this long, then the window shows. */
    const val HOLD_MS = 1000L

    /** The route of [state]; total over [EnrolState], so a new state does not compile until it has a route. */
    fun route(state: EnrolState): Route =
        when (state) {
            EnrolState.FIRST_RUN -> Route.ENROL_FIRST_RUN
            EnrolState.REVOKED -> Route.ENROL_REVOKED
            EnrolState.ENROLLED -> Route.HOME
            EnrolState.STORAGE_ERROR -> Route.STORAGE_ERROR
        }

    /**
     * Reads the stores through [starter] (blocks: off the main thread only) and returns the route. A read that throws
     * is [EnrolRead.Unreadable], which routes to PS-17 F6: an enrolled phone must not look unenrolled (E104). Only
     * `Exception` is caught; an `Error` is not a store fault.
     */
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // reason: the failure IS the answer; no message kept
    fun route(starter: EnrolStarter): Route {
        val read =
            try {
                EnrolRead.Facts(enrolled = starter.enrolled(), revoked = starter.revoked())
            } catch (e: Exception) {
                EnrolRead.Unreadable
            }
        return route(enrolState(read))
    }
}
