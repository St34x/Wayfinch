// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.revoke

import app.hudcompanion.core.revoke.RevocationHook
import app.hudcompanion.core.revoke.RevocationSequence
import app.hudcompanion.core.revoke.RevocationStep

/**
 * T1.264b (SEC S1): adds [hook] to step 5 (`WIPE_CONTENT`) of [sequence], the one place a local content store (the
 * to-do list) is wiped on a revocation. It only registers: the hook runs with the sequence, never here. The enrol
 * sources name no revocation step (SEC-SPEC-09), so the step is named here, beside [registerIdentityWipe].
 */
internal fun registerContentWipe(
    sequence: RevocationSequence,
    hook: RevocationHook,
) {
    sequence.register(RevocationStep.WIPE_CONTENT, hook)
}
