// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import app.hudcompanion.protocol.enroll.EnrolmentPayload

/**
 * What the enrolment screen shows (T1.23k, T1.23l, T1.23m; T1.23n adds `Input`). It holds the one
 * parser output, never a payload rebuilt field by field, and is kept in memory only (no file, no
 * `onSaveInstanceState`). No state carries an exception message.
 */
internal sealed interface EnrolScreenState {
    /** The link did not parse, or the attempt sent nothing (`EnrolResult.NotUsable`): a fixed text. */
    data object NotUsable : EnrolScreenState

    /**
     * "Enrol at [EnrolmentPayload.Parsed.host]" of [parsed]; the tap is [ready] only after the start-up check returned
     * (SEC T1.23n I-3) and only once (one tap, one attempt). On an [enrolled] phone the tap only shows
     * [ReEnrolConfirm].
     */
    data class ConfirmHost(
        val parsed: EnrolmentPayload.Parsed,
        val ready: Boolean,
        val enrolled: Boolean = false,
    ) : EnrolScreenState

    /** SAT-PL-4A (T1.23m, T1.376a PS-13): the re-enrol confirm; only its tap starts the attempt for [parsed]. */
    data class ReEnrolConfirm(
        val parsed: EnrolmentPayload.Parsed,
    ) : EnrolScreenState

    /**
     * An attempt's marker is on disk (`EnrolEntry.hasPendingMarker()`, SEC T1.23k0 I-5), or the tap found another
     * payload's attempt running (SAT-PL-49, T1.23m): nothing is sent.
     */
    data object Busy : EnrolScreenState

    /** The enrolment entry threw before the tap (secure storage not available, SEC T1.23k0 I-3): a fixed text. */
    data object Failed : EnrolScreenState

    /**
     * The attempt runs: compare [fingerprint] (T1.23c, of the attempt's key; null until it exists) with the root-side
     * confirmation card.
     */
    data class Waiting(
        val fingerprint: String?,
    ) : EnrolScreenState

    /** `EnrolResult.Stored` of a live attempt: [deviceId] next to the key [fingerprint] (SAT-PL-4B), then the app. */
    data class Success(
        val deviceId: String,
        val fingerprint: String,
    ) : EnrolScreenState

    /** `EnrolResult.Failed`, or the attempt threw or was cancelled (catch rule): "enrolment failed". */
    data object AttemptFailed : EnrolScreenState

    /** `EnrolResult.AskNewLink` (`NoAnswer`): the code may be spent, ask the operator for a new enrolment link. */
    data object AskNewLink : EnrolScreenState

    /**
     * T1.23n: started without `intent.data`, the paste field and "Paste"; the tap is [ready] only after the start-up
     * check returned. The pasted text goes through the same parse and [ConfirmHost] as a link. M45: a refused paste
     * comes back here with the refusal's name in [refused] (no input text), so the user can paste again. T1.376a RE-1
     * step 2: [reenrol] (an enrolled phone, read from the stored identity) shows the "Enrol again" title and notice.
     */
    data class Input(
        val ready: Boolean,
        val refused: String? = null,
        val reenrol: Boolean = false,
    ) : EnrolScreenState

    /** T1.23n: a start-up `Stored` (T1.23h, no device id): a fixed "enrolled" text, then the app. */
    data object Enrolled : EnrolScreenState

    /** T1.23n: a start-up `Failed` (a kill during an attempt, SEC N-a): "did not finish", ask for a new link. */
    data object StartupFailed : EnrolScreenState
}
