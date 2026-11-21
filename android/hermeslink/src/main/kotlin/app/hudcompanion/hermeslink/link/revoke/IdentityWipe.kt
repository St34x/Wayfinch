// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.revoke

import app.hudcompanion.core.revoke.RevocationSequence
import app.hudcompanion.core.revoke.RevocationStep

/**
 * T1.371 [operator 2026-11-04]: a revocation erases the whole device identity, not only the token. Registers two more
 * step-3 (`WIPE_SECRETS`) hooks on [sequence], after the token wipe of [RevokeWiring]: the server trust record
 * ([trust], `ServerTrustStore.wipe`) and the Keystore identity aliases ([keys], `DeviceKeys.wipeIdentity`). Each hook
 * throws when its wipe reports false, so the sequence logs the failure by type; a later step still runs. With all
 * three gone the phone is not enrolled (`isEnrolled`) and the start screen opens the enrolment screen. The revoked
 * flag (step 0) stays until a new enrolment clears it, so a wipe that failed still leaves the phone "not enrolled";
 * `EnrolEntry` re-runs the sequence once at the next process start (SEC I1), which repeats the wipe.
 */
internal fun registerIdentityWipe(
    sequence: RevocationSequence,
    trust: () -> Boolean,
    keys: () -> Boolean,
) {
    sequence.register(RevocationStep.WIPE_SECRETS) { check(trust()) { "not wiped: trust record" } }
    sequence.register(RevocationStep.WIPE_SECRETS) { check(keys()) { "not wiped: identity aliases" } }
}
