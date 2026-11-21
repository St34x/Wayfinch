// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.typeName
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import java.security.GeneralSecurityException
import java.security.ProviderException

/**
 * Runs one signing call; a checked Keystore error or the runtime `ProviderException` is logged as `enrol_sign failed`
 * with its type name and gives null (SEC N-5 of T1.321: the caller logs type names only and sends nothing). Any other
 * exception escapes, also with nothing sent. One catch per function (KB `detekt-unreachable-catch-block-jdk-types.md`).
 */
internal fun guardedSign(
    log: EnrolAnswerLog,
    sign: () -> ByteArray,
): ByteArray? =
    try {
        providerGuardedSign(log, sign)
    } catch (e: GeneralSecurityException) {
        log.code("enrol_sign failed error=${typeName(e)}")
        null
    }

private fun providerGuardedSign(
    log: EnrolAnswerLog,
    sign: () -> ByteArray,
): ByteArray? =
    try {
        sign()
    } catch (e: ProviderException) {
        log.code("enrol_sign failed error=${typeName(e)}")
        null
    }
