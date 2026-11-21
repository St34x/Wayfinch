// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

/**
 * What the launch router read off the stores (`10-phone-screens.md` PS-00 Route, event matrix AS-00): the stores'
 * answer, or [Unreadable] when the read threw. The router does the read and the catch; this core only decides.
 */
internal sealed interface EnrolRead {
    /** The read returned: an identity is installed ([enrolled]) and the revoked flag is set ([revoked]). */
    data class Facts(
        val enrolled: Boolean,
        val revoked: Boolean,
    ) : EnrolRead

    /** The secure storage read threw (E104, E35); nothing is known about the enrolment. */
    data object Unreadable : EnrolRead
}

/** Where the app stands with its enrolment (T1.381a); the router opens one screen per value (T1.382a). */
internal enum class EnrolState {
    /** AS-10: not enrolled, no revoked flag -> PS-10 first-run. */
    FIRST_RUN,

    /** AS-31: the revoked flag is set -> PS-10 revoked variant, until a new enrolment succeeds (E30 clears it). */
    REVOKED,

    /** Enrolled (AS-20..AS-28) -> PS-21 Home; the only state in which the link row shows a link state. */
    ENROLLED,

    /** AS-14 F6: the store read threw -> PS-17 F6, never the paste input (an enrolled phone must look enrolled). */
    STORAGE_ERROR,
}

/**
 * Maps the router's [read] to the [EnrolState]. First match wins: an unreadable store is [EnrolState.STORAGE_ERROR]
 * (a partial read is no answer); the revoked flag beats an installed identity (the flag stays until E30 clears it);
 * then enrolled or first run.
 */
internal fun enrolState(read: EnrolRead): EnrolState =
    when {
        read !is EnrolRead.Facts -> EnrolState.STORAGE_ERROR
        read.revoked -> EnrolState.REVOKED
        read.enrolled -> EnrolState.ENROLLED
        else -> EnrolState.FIRST_RUN
    }
