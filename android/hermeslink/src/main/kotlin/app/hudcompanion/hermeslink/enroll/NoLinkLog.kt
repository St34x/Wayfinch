// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.protocol.enroll.EnrolAnswerLog

/** The three log ports of the enrolment graph [EnrolEntry] builds, as one type (T1.23k0). */
internal interface LinkLog :
    EnrolAnswerLog,
    IdentityLog,
    RevocationLog

/**
 * A log of the enrolment graph that writes nothing, nowhere (T1.23k0): a test double only. The shipped log is the app
 * logger `AppLog` (T1.338; 09-log, SAT-PL-09); no main file but this one names this object.
 */
internal object NoLinkLog : LinkLog {
    override fun code(code: String): Unit = Unit

    override fun line(text: String): Unit = Unit
}
