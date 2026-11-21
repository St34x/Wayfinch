// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.revoke.spkiSha256Hex
import java.security.cert.X509Certificate

/**
 * T1.376a, B1 (SEC-SPEC-01): a revocation signal is stale when the attempt or session it came on was built from an
 * identity ([generation], the SPKI SHA-256 of that attempt's leaf) that is no longer the stored one (a re-enrolment
 * swap replaced it), or when the link was [retired] by a committed swap (QA I-1: the swap may still be writing the new
 * files over the old ones). The stored identity is read at signal time; the signal's side is the attempt's, never
 * "the current identity" (that would always match). Unknown on either side (no attempt yet, no stored identity, a read
 * that throws) is not stale: the wipe runs. A stale signal leaves no trace of the old generation: the read retires
 * any installed alias but the newest (`DeviceKeys.activeAlias`), and the stored leaf replaces the old one as the
 * identity a later revocation records. Used by [HermesLink] only (moved out of its file for the size limit).
 */
internal fun staleSignal(
    generation: String?,
    retired: Boolean,
    parts: LinkParts,
): Boolean {
    val stored = if (generation == null && !retired) null else storedLeaf(parts.source)
    val stale = retired || (stored != null && spkiSha256Hex(stored) != generation)
    if (stale) parts.log.line("link: revoked signal stale=true")
    if (stale) parts.revoke.remember(stored)
    return stale
}

@Suppress("TooGenericExceptionCaught") // reason: any read failure falls back to the wipe, never to a skip
private fun storedLeaf(source: LinkSource): X509Certificate? =
    try {
        source.inputs().identity?.leaf
    } catch (_: Exception) {
        null
    }
