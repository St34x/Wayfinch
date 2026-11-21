// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TrustLoad
import java.util.Base64

/** A process death at a step: an `Error`, so the swap's catch rule (`Exception` only) never swallows it. */
internal class Kill : Error("kill")

/**
 * The disk of one phone for the swap rows (T1.376a): the current identity (installed aliases, token, trust, revoked
 * flag), the staged records and the swap record. Every write goes through [hit], which kills the process
 * (`before:<step>` / `after:<step>`), fails the step (false) or throws an exception (`throw:<step>`).
 */
internal class SwapWorld {
    val aliases = mutableSetOf(OLD_ALIAS, NEW_ALIAS) // the old identity and the pending key of the attempt
    var installed: String? = OLD_ALIAS
    var token: String? = OLD_TOKEN
    var trustOrigin: String? = OLD_ORIGIN
    var revoked = false
    var stagedToken: String? = null
    var stagedOrigin: String? = null
    var record: SwapCommit? = null
    var recordUnreadable = false
    var stagedDamaged = false
    val faults = mutableSetOf<String>()
    val lines = mutableListOf<String>()

    /** The link side of the swap (SEC-SPEC-02); [onInstall] runs inside `install`, before the old key is retired. */
    val links = SwapLinks()
    var onInstall: () -> Unit = {}

    /** Every step that wrote, in order. */
    val order = mutableListOf<String>()

    fun hit(
        step: String,
        write: () -> Unit,
    ): Boolean {
        killAt("before:$step")
        check("throw:$step" !in faults) { "fault" }
        if ("fail:$step" in faults) return false
        write()
        order += step
        killAt("after:$step")
        return true
    }

    private fun killAt(point: String) {
        if (point in faults) throw Kill()
    }

    /** The one complete identity, or null when the token, trust and key do not belong together. */
    fun complete(): String? =
        when {
            isOld() -> "OLD"
            isNew() -> "NEW"
            else -> null
        }

    private fun isOld() = installed == OLD_ALIAS && token == OLD_TOKEN && trustOrigin == OLD_ORIGIN && !revoked

    private fun isNew() =
        installed == NEW_ALIAS && token == NEW_TOKEN && trustOrigin == NEW_ORIGIN && !revoked &&
            aliases == setOf(NEW_ALIAS)

    /** E95: the revocation's wipe of the CURRENT identity only (the pending alias is not part of it). */
    fun revokeCurrent() {
        aliases.retainAll(setOf(NEW_ALIAS))
        installed = null
        token = null
        trustOrigin = null
        revoked = true
    }

    val staged =
        object : StagedRecords {
            override fun save(
                token: Token,
                trust: TrustLoad.Trusted,
            ) = hit("stage") {
                stagedToken = token.value
                stagedOrigin = trust.origin
            }

            override fun load(): Staged {
                val token = stagedToken
                val origin = stagedOrigin
                return when {
                    stagedDamaged -> Staged.Damaged
                    token == null && origin == null -> Staged.Absent
                    token == null || origin == null -> Staged.Damaged
                    else -> Staged.Present(Token(token), trusted(origin))
                }
            }

            /** Two deletes, both always tried, as [StagedStores.wipe]: a kill between them leaves one file. */
            override fun wipe(): Boolean {
                val tokenGone = hit("unstage_token") { stagedToken = null }
                return hit("unstage_trust") { stagedOrigin = null } && tokenGone
            }
        }

    val swapRecord =
        object : SwapRecord {
            override fun write(commit: SwapCommit) = hit("commit") { record = commit }

            override fun read(): SwapCommit? = if (recordUnreadable) error("unreadable") else record

            override fun clear() = hit("clear") { record = null }
        }

    val current =
        object : CurrentIdentity {
            override fun clearRevokedFor(certDer: ByteArray) = hit("flags") { revoked = false }

            override fun saveToken(token: Token) = hit("token") { this@SwapWorld.token = token.value }

            override fun saveTrust(trust: TrustLoad.Trusted) = hit("trust") { trustOrigin = trust.origin }

            override fun stopOldLink() = hit("stop_old") { links.stopOld() }

            override fun install(
                alias: String,
                certDer: ByteArray,
            ) = hit("install") {
                onInstall()
                check(alias in aliases) { "no such key" }
                installed = alias
                aliases.retainAll(setOf(alias))
            }
        }

    fun swap(): IdentitySwap = IdentitySwap(staged, swapRecord, current) { lines += it }

    companion object {
        const val OLD_ALIAS = "hermeslink-id-old"
        const val NEW_ALIAS = "hermeslink-id-new"
        const val OLD_TOKEN = "old-token-7a1"
        const val NEW_TOKEN = "new-token-3c9"
        const val OLD_ORIGIN = "https://old.example"
        const val NEW_ORIGIN = "https://new.example"

        /** The two deletes of the staged files: after the record is cleared (REV R-1). */
        val UNSTAGE = listOf("unstage_token", "unstage_trust")

        /** Every write of a swap, in order. */
        val STEPS = listOf("stage", "commit", "stop_old", "token", "trust", "flags", "install", "clear") + UNSTAGE

        fun trusted(origin: String) =
            TrustLoad.Trusted(origin, listOf("sha256/" + Base64.getEncoder().encodeToString(ByteArray(32) { 7 })))

        fun newIdentity() = NewIdentity(NEW_ALIAS, byteArrayOf(1, 2, 3), Token(NEW_TOKEN), trusted(NEW_ORIGIN))
    }
}
