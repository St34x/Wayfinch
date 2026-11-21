// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.protocol.enroll.EnrolAnswerLog

/** The new identity of an enrolment that returned success (T1.376a, ARC-3): its alias, certificate, token, trust. */
internal class NewIdentity(
    val alias: String,
    val certDer: ByteArray,
    val token: Token,
    val trust: TrustLoad.Trusted,
) {
    override fun toString(): String = "NewIdentity(redacted)"
}

/** What [StagedRecords.load] found. */
internal sealed interface Staged {
    class Present(
        val token: Token,
        val trust: TrustLoad.Trusted,
    ) : Staged

    data object Absent : Staged

    /** Something is there but does not open: never used, never guessed at. */
    data object Damaged : Staged
}

/**
 * The new token and trust record of a swap, in their own sealed files under their own keys, never the current
 * identity's (T1.376a): writing or wiping them leaves the current identity untouched.
 */
internal interface StagedRecords {
    fun save(
        token: Token,
        trust: TrustLoad.Trusted,
    ): Boolean

    fun load(): Staged

    fun wipe(): Boolean
}

/** The committed swap on disk: alias and certificate DER (public data only; no token, no pin, no code). */
internal class SwapCommit(
    val alias: String,
    val certDer: ByteArray,
)

/** The commit point of a swap: one synchronous write of [SwapCommit]; [read] throws when it cannot read. */
internal interface SwapRecord {
    fun write(commit: SwapCommit): Boolean

    fun read(): SwapCommit?

    fun clear(): Boolean
}

/**
 * The writers of the current identity, in swap order. Each is idempotent: a swap resumed after a kill runs them
 * again. [install] makes [SwapCommit.alias] the identity and retires every other identity alias (the old key).
 */
internal interface CurrentIdentity {
    fun clearRevokedFor(certDer: ByteArray): Boolean

    fun saveToken(token: Token): Boolean

    fun saveTrust(trust: TrustLoad.Trusted): Boolean

    /** SEC-SPEC-02: stops the link built from the old key ([SwapLinks.stopOld]); runs before [install]. */
    fun stopOldLink(): Boolean

    fun install(
        alias: String,
        certDer: ByteArray,
    ): Boolean
}

/**
 * The kill-safe identity swap of a re-enrolment (T1.376a, ARC-3, INV-4): the old identity stays whole until the new
 * one is committed, and is replaced only after the commit. [commit]: (1) the new token and trust are staged in their
 * own files ([StagedRecords]); (2) the [SwapRecord] is written: the commit point; (3) [finish]: the link built from
 * the old key stopped ([CurrentIdentity.stopOldLink], SEC-SPEC-02: no attempt with the old key after the commit; QA
 * I-1: first, so no late revocation signal of the old identity can wipe the new files written next), then the token
 * and trust written over the current ones, then the revoked flags cleared for the new certificate (never over an old
 * token: a revoked phone stays revoked until the new token is on disk), then the new key installed (which retires the
 * old
 * key; the flags are clear by then, so a revocation re-run at the next start never wipes the new key), the record
 * cleared, then the staged files wiped (a leftover without a record is dropped at the next start: no swap can stay
 * stuck between the two deletes, REV R-1). A failure or kill before (2) leaves the old
 * identity untouched and the staged files are dropped ([resume] or the failure itself). A failure or kill after (2)
 * keeps the record, and [resume] (once per process, before the link reads the stores) finishes the swap, so the NEW
 * identity is the one left. An unreadable record or damaged staged files fail closed: nothing is written or wiped.
 * A revocation of the old identity during the wait (E95) wipes only the current files and installed keys: the
 * staged files and the pending key are not part of it, so the swap still finishes.
 */
internal class IdentitySwap(
    private val staged: StagedRecords,
    private val record: SwapRecord,
    private val current: CurrentIdentity,
    private val log: EnrolAnswerLog,
) {
    /** How a [commit] or [resume] ended. */
    enum class Outcome {
        /** The new identity is the current one, complete. */
        SWAPPED,

        /** Nothing was committed: the old identity is untouched. */
        NOT_COMMITTED,

        /** Committed but a step failed: the record stays and the next [resume] finishes the swap. */
        UNFINISHED,
    }

    /** Stages [new], commits, finishes; see the class. Never touches the current identity before the commit. */
    fun commit(new: NewIdentity): Outcome {
        val stagedOk = step("stage") { staged.save(new.token, new.trust) }
        if (!stagedOk || !step("commit") { record.write(SwapCommit(new.alias, new.certDer)) }) {
            step("unstage") { staged.wipe() }
            log.code("identity swap result=not_committed")
            return Outcome.NOT_COMMITTED
        }
        return finish(SwapCommit(new.alias, new.certDer))
    }

    /**
     * At start: a committed swap is finished; staged files with no commit (a kill before the commit point) are
     * dropped; null when there was nothing to do. A record that cannot be read touches nothing ([Outcome.UNFINISHED]).
     */
    fun resume(): Outcome? {
        val read = caught(log, "swap_read") { record.read() }
        val commit = read.getOrNull()
        return when {
            read.isFailure -> Outcome.UNFINISHED.also { log.code("identity swap result=unreadable") }
            commit == null -> null.also { dropUncommitted() }
            else -> finish(commit)
        }
    }

    /** Staged files with no commit record: a kill before the commit point; never the current identity. */
    private fun dropUncommitted() {
        val staging = caught(log, "staged_peek") { staged.load() }.getOrNull()
        if (staging != Staged.Absent) step("unstage") { staged.wipe() }
    }

    private fun finish(commit: SwapCommit): Outcome {
        // QA I-1: the old link is stopped (its later revocation signals stale) BEFORE the new files go over the old
        // ones, so no signal of the old identity can wipe what the swap writes
        val stopped = step("stop_old") { current.stopOldLink() }
        val records = caught(log, "staged_read") { staged.load() }.getOrDefault(Staged.Damaged)
        val written =
            stopped &&
                when (records) {
                    is Staged.Present -> writeCurrent(commit, records)

                    Staged.Absent -> true

                    // never half wiped under a record (it goes first, R-1): damaged files, fail closed
                    Staged.Damaged -> false
                }
        val done =
            written &&
                step("install") { current.install(commit.alias, commit.certDer) } &&
                step("clear") { record.clear() }
        // REV R-1: the record goes BEFORE the staged files, so a kill or failure inside their two deletes leaves no
        // record: the next start drops what is left ([dropUncommitted]) and the link is never refused for good
        if (done) step("unstage") { staged.wipe() }
        log.code("identity swap result=${if (done) "ok" else "unfinished"}")
        return if (done) Outcome.SWAPPED else Outcome.UNFINISHED
    }

    private fun writeCurrent(
        commit: SwapCommit,
        records: Staged.Present,
    ): Boolean =
        step("token") { current.saveToken(records.token) } &&
            step("trust") { current.saveTrust(records.trust) } &&
            step("flags") { current.clearRevokedFor(commit.certDer) }

    /** One step under [caught]: a throw or a false is a failed step, logged by name. */
    private inline fun step(
        name: String,
        block: () -> Boolean,
    ): Boolean {
        val ok = caught(log, "swap_$name") { block() }.getOrDefault(false)
        if (!ok) log.code("identity swap step=$name failed")
        return ok
    }
}
