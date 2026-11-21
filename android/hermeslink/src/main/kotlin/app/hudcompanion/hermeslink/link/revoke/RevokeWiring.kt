// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.revoke

import android.content.SharedPreferences
import app.hudcompanion.core.revoke.PersistedRevokedFlag
import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.core.revoke.RevocationResult
import app.hudcompanion.core.revoke.RevocationSequence
import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TokenStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import kotlin.coroutines.cancellation.CancellationException

/**
 * The real steps of the revocation sequence in the link module: step 0 stores the flag, step 3 wipes the token; the
 * process's `EnrolEntry` adds the trust record and the identity aliases to step 3 (T1.371, [registerIdentityWipe]).
 * Step 1, stopping the link, is registered by `HermesLink`; steps 2 and 4-6 have no owner yet. The app holds one
 * [RevokeWiring] per preference file (one `PersistedRevokedFlag` per storage).
 *
 * Step 3 marks the wipe pending, wipes, and clears the mark only when `TokenStore.wipe()` returned true; a re-run
 * (the revoked flag or the wipe-pending flag makes [resumeAtStart] re-run every step) repeats it while the mark is set.
 * The canary (`link_canary`, SEC SF-3) lives in the same file: preferences that read empty while a token is stored
 * count as unreadable.
 */
public class RevokeWiring(
    prefs: SharedPreferences,
    private val tokens: TokenStore,
    log: RevocationLog,
) {
    /** Internal (SEC SF-12): its `clearAfterNewEnrolment` would skip the pending-first order of R2-SF1. */
    @get:JvmSynthetic
    internal val flag: PersistedRevokedFlag = PersistedRevokedFlag(PrefsRevokedFlagStorage(prefs))
    private val pending = WipePending(prefs)
    private val canary = CommittedPref(prefs, CANARY)

    @Volatile
    private var identity = UNKNOWN

    public val sequence: RevocationSequence =
        RevocationSequence(flag, log).apply {
            register(RevocationStep.PERSIST_FLAG) { flag.set(identity) }
            register(RevocationStep.WIPE_SECRETS) { wipeToken() }
        }

    /**
     * The start check (SEC SF-1, SF-3): re-runs the whole sequence when the revoked flag or the wipe-pending flag is
     * set, so a flag write that failed is written again and the token wipe is repeated: at the next process start,
     * and at each `HermesLink.start()` of this process while its run's flag write failed (SEC SF-11, through
     * `LinkStates.resumeAtStart`); reading the flag commits it again (`CommittedPref`). Throws when either cannot be
     * read, and when the canary is missing while a token is stored (`Unreadable` counts as stored). [leaf] gives the
     * stored device certificate for step 0 of a re-run (SEC N-8); it is read only when the sequence re-runs. The
     * canary is read first, so no commit precedes the canary read (SF-3); with the canary missing, a flag read may
     * still re-commit a value only in memory (`CommittedPref`) before the throw.
     */
    public fun resumeAtStart(leaf: () -> X509Certificate? = { null }): RevocationResult? {
        val armed = canary.read() != null
        val set = flag.isSet() || pending.isSet()
        check(set || armed || tokens.load() == TokenLoad.Missing) { "link preferences lost" }
        if (!set) return null
        remember(runCatching { leaf() }.getOrNull())
        return sequence.run()
    }

    /**
     * Enrolment (T1.23e) calls this after the certificate check and before `TokenStore.save`; throws if not stored.
     * It cannot be undone. Enrolment wipes the stored token after this call and before [clearAfterNewEnrolment]; a
     * failed wipe aborts with no clear (both flags kept, so the next start re-runs the revocation), and any later
     * abort wipes again. Otherwise the next start could connect once with an old, perhaps revoked, token.
     */
    public fun armCanary(): Unit = canary.write(ARMED)

    /**
     * Re-enrolment (T1.23e) calls this before it saves a new token (R2-SF1): clears the wipe-pending flag first, then
     * the revoked flag for [newIdentity]. False (abort the enrolment) when either cannot be written, or the flag
     * refuses [newIdentity]. A `CancellationException` is rethrown.
     */
    public fun clearAfterNewEnrolment(newIdentity: String): Boolean =
        runCatching {
            pending.clear()
            flag.clearAfterNewEnrolment(newIdentity)
        }.getOrElse { if (it is CancellationException) throw it else false }

    /** The device certificate the link connects with: its SPKI SHA-256 is the identity step 0 records; null: kept. */
    public fun remember(leaf: X509Certificate?) {
        if (leaf == null) return
        identity = spkiSha256Hex(leaf)
    }

    private fun wipeToken() {
        runCatching { pending.mark() } // a broken store must not stop the wipe itself
        check(tokens.wipe()) { "token not wiped" }
        pending.clear()
    }

    private companion object {
        /** Not a SPKI hash: a flag set before any identity was seen is replaced by the next well-formed one. */
        const val UNKNOWN = "unknown"
        const val CANARY = "link_canary"
        const val ARMED = "1"
    }
}

/**
 * The identity form step 0 records and `clearAfterNewEnrolment` takes: lower-case hex SHA-256 of [cert]'s SPKI. The
 * one helper of [RevokeWiring.remember] and the enrolment's flag clear (T1.23n item 5).
 */
internal fun spkiSha256Hex(cert: X509Certificate): String =
    MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded).joinToString("") { "%02x".format(it) }
