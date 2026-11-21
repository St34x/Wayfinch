// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import android.content.SharedPreferences
import app.hudcompanion.hermeslink.identity.ServerTrustStore
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.identity.TrustLoad
import java.util.Base64

/**
 * [StagedRecords] over a token store and a trust store of their own (T1.376a): separate files under separate
 * Keystore keys from the current identity's, so a revocation's wipe of the current identity (E95) never reaches them.
 * Both present: [Staged.Present]; both missing: [Staged.Absent]; anything else: [Staged.Damaged].
 */
internal class StagedStores(
    private val tokens: TokenStore,
    private val trust: ServerTrustStore,
) : StagedRecords {
    override fun save(
        token: Token,
        trust: TrustLoad.Trusted,
    ): Boolean = tokens.save(token) && this.trust.save(trust)

    override fun load(): Staged {
        val token = tokens.load()
        val record = trust.load()
        return when {
            token is TokenLoad.Present && record is TrustLoad.Trusted -> Staged.Present(token.token, record)
            token == TokenLoad.Missing && record == TrustLoad.Missing -> Staged.Absent
            else -> Staged.Damaged
        }
    }

    /** Both wipes are always tried. */
    override fun wipe(): Boolean {
        val tokenGone = tokens.wipe()
        return trust.wipe() && tokenGone
    }
}

/**
 * [SwapRecord] in private preferences: alias and certificate DER (base64) in one checked synchronous `commit()`, so
 * `true` means both are on disk. A half record (one key only) reads as an error: [IdentitySwap.resume] fails closed.
 */
internal class PrefsSwapRecord(
    private val prefs: SharedPreferences,
) : SwapRecord {
    override fun write(commit: SwapCommit): Boolean =
        prefs
            .edit()
            .putString(ALIAS, commit.alias)
            .putString(CERT, Base64.getEncoder().encodeToString(commit.certDer))
            .commit()

    override fun read(): SwapCommit? {
        val alias = prefs.getString(ALIAS, null)
        val cert = prefs.getString(CERT, null)
        if (alias == null && cert == null) return null
        check(alias != null && cert != null) { "half swap record" }
        return SwapCommit(alias, Base64.getDecoder().decode(cert))
    }

    override fun clear(): Boolean =
        prefs
            .edit()
            .remove(ALIAS)
            .remove(CERT)
            .commit()

    private companion object {
        const val ALIAS = "swap_alias"
        const val CERT = "swap_cert"
    }
}
