// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.DeviceKeys
import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.InstallResult
import app.hudcompanion.hermeslink.identity.ServerTrustStore
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.identity.typeName
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.hermeslink.link.revoke.spkiSha256Hex
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolFailure
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import java.io.ByteArrayInputStream
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Duration
import kotlin.coroutines.cancellation.CancellationException

/**
 * What one enrolment attempt came to (T1.23e; kinds split by T1.389, ARC-7, PS-17 F1-F9). Never carries the token or
 * the one-time code. Code kept (no byte of the request left, so Try again sends the same code without pasting):
 * [Offline], [Unverified]. Every kind but [Stored] left the current identity untouched.
 */
public sealed interface EnrolResult {
    /**
     * Identity, token and pins are stored; [deviceId] is the server's id of this phone. It is empty
     * (`EnrolAttempt.UNKNOWN_DEVICE_ID`) when the start-up check gives this result.
     */
    public data class Stored(
        public val deviceId: String,
    ) : EnrolResult

    /**
     * "Enrolment didn't work" (F-6.6, UX-LINK-13): `400`, `413`, any other status (a marked `403` too, SEC-SPEC-09:
     * never the revoke path), a bad answer, a refused key or any throw. Nothing was stored; Try again or paste a new
     * code. Never "tell the operator" (the user is the operator).
     */
    public data object Failed : EnrolResult

    /** Nothing was sent, so the code is not spent, but the payload itself is refused: "link not usable". */
    public data object NotUsable : EnrolResult

    /** No answer within the wait (F-6.2, E29): the code is used up, so paste a new one. */
    public data object AskNewLink : EnrolResult

    /** No connection before the request left (F-6.3, E32, UX-LINK-11, H-26): the code is kept for Try again. */
    public data object Offline : EnrolResult

    /** The TLS handshake or the pins refused before the request left (F8, E26): the code is kept for Try again. */
    public data object Unverified : EnrolResult

    /** The connection dropped after the request left (F-6.4, E32a): the code may be used; Try again may give `404`. */
    public data object Lost : EnrolResult

    /** `404` (F-6.1, E24): the code expired or was used; paste a new one. */
    public data object CodeGone : EnrolResult

    /**
     * `429` / `503` (F-6.5, E31a, UX-LINK-12): Try again stays disabled for [retryAfter] (the `Retry-After`
     * delta-seconds, at most 10 min; zero when the server named none).
     */
    public data class Busy(
        public val retryAfter: Duration,
    ) : EnrolResult

    /** The attempt was stopped (`EnrolEntry.cancel`, F9, E97): socket closed, pending key abandoned. */
    public data object Cancelled : EnrolResult
}

/**
 * Maps [outcome] with no `else`: only an issued answer reaches [store]; any result but [EnrolResult.Stored] calls
 * [abandon] (the pending alias). [EnrolOutcome.NotSent] gives [EnrolResult.Offline] / [EnrolResult.Unverified] for a
 * failure before the request left, else [EnrolResult.NotUsable]; [EnrolOutcome.NoAnswer] [EnrolResult.AskNewLink]
 * when timed out, else [EnrolResult.Lost]; [EnrolOutcome.Cancelled] [EnrolResult.Cancelled]; a failure answer its
 * kind ([answered]). No branch reaches the revoke wiring: a marked `403` here is a [EnrolResult.Failed] (SEC-SPEC-09).
 */
internal fun settle(
    outcome: EnrolOutcome,
    abandon: () -> Unit,
    store: (EnrolAnswer.Issued) -> EnrolResult,
): EnrolResult {
    val result =
        when (outcome) {
            is EnrolOutcome.NotSent -> notSent(outcome.reason)
            is EnrolOutcome.NoAnswer -> if (outcome.timedOut) EnrolResult.AskNewLink else EnrolResult.Lost
            is EnrolOutcome.Answered -> answered(outcome, store)
            EnrolOutcome.Cancelled -> EnrolResult.Cancelled
        }
    if (result !is EnrolResult.Stored) abandon()
    return result
}

private fun notSent(reason: String): EnrolResult =
    when (reason) {
        NOT_SENT_OFFLINE -> EnrolResult.Offline
        NOT_SENT_UNVERIFIED -> EnrolResult.Unverified
        else -> EnrolResult.NotUsable // BAD_PINS, BAD_ORIGIN: the payload itself is refused
    }

private fun answered(
    outcome: EnrolOutcome.Answered,
    store: (EnrolAnswer.Issued) -> EnrolResult,
): EnrolResult =
    when (val answer = outcome.answer) {
        is EnrolAnswer.Issued -> store(answer)
        is EnrolAnswer.Failed -> failure(answer.kind, outcome.retryAfter)
    }

private fun failure(
    kind: EnrolFailure,
    retryAfter: Duration,
): EnrolResult =
    when (kind) {
        EnrolFailure.REFUSED -> EnrolResult.CodeGone
        EnrolFailure.RATE_LIMITED, EnrolFailure.UNAVAILABLE -> EnrolResult.Busy(retryAfter)
        EnrolFailure.BAD_ANSWER, EnrolFailure.BAD_REQUEST -> EnrolResult.Failed
        EnrolFailure.TOO_LARGE, EnrolFailure.UNEXPECTED_STATUS -> EnrolResult.Failed
    }

/**
 * The caller catch rule of `enroll/` for the client and Keystore calls: [block]'s value, or a failure after one log
 * line `enrol <step> failed error=<type name>` (never the message, `toString()` or a stack trace). Catches
 * [Exception], never `Throwable`; a [CancellationException] is rethrown; an [InterruptedException] restores the
 * thread's interrupt flag before the failure is returned. The restored flag may not survive the next preference
 * commit (the marker clear in `EnrolAttempt.run`, a `CommittedPref` write inside the handling; AOSP `commit()` waits
 * and may consume it): a caller decides that an attempt was cancelled by the attempt's own state, never by
 * `Thread.isInterrupted()` after `run()` returns (T1.23n item 3).
 */
@Suppress("TooGenericExceptionCaught", "InstanceOfCheckForException") // reason: any runtime type fails closed
internal inline fun <T> caught(
    log: EnrolAnswerLog,
    step: String,
    block: () -> T,
): Result<T> =
    try {
        Result.success(block())
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        if (e is InterruptedException) Thread.currentThread().interrupt()
        log.code("enrol $step failed error=${typeName(e)}")
        Result.failure(e)
    }

/**
 * The stores one enrolment writes, the revoke wiring whose flags it clears (T1.23e), and the staged records and swap
 * record of the kill-safe swap (T1.376a, ARC-3): the new token and trust wait there until the commit.
 */
internal data class EnrolStores(
    val keys: DeviceKeys,
    val tokens: TokenStore,
    val trust: ServerTrustStore,
    val revoke: RevokeWiring,
    val staged: StagedRecords,
    val swapRecord: SwapRecord,
    val links: SwapLinks = SwapLinks(),
)

/** [CurrentIdentity] over the stores of the process: the swap's writers of the current identity. */
private class CurrentStores(
    private val stores: EnrolStores,
) : CurrentIdentity {
    override fun clearRevokedFor(certDer: ByteArray): Boolean =
        x509(certDer)?.let { stores.revoke.clearAfterNewEnrolment(spkiSha256Hex(it)) } ?: false

    override fun saveToken(token: Token): Boolean = stores.tokens.save(token)

    override fun saveTrust(trust: TrustLoad.Trusted): Boolean = stores.trust.save(trust)

    override fun stopOldLink(): Boolean {
        stores.links.stopOld()
        return true
    }

    override fun install(
        alias: String,
        certDer: ByteArray,
    ): Boolean = stores.keys.install(alias, certDer) == InstallResult.INSTALLED

    private fun x509(der: ByteArray): X509Certificate? =
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as? X509Certificate
}

/** The steps before the swap, as the log names them (lower case). */
private enum class StoreStep {
    CERT,
    TRUST,
    CANARY,
    SWAP,
}

/**
 * The result handling of one attempt (T1.23e, T1.376a): (1) an issued `200`; (2) the certificate's key equals the
 * pending key's SPKI byte for byte, before any store write; (3) [RevokeWiring.armCanary]; (4) the [IdentitySwap]:
 * the new token and trust staged, the commit record written, then the token and trust written over the current
 * ones, the revoked flags cleared for the new SPKI and [DeviceKeys.install] last, which retires the old key. Nothing of
 * the current identity (key, token, trust, flags) is touched before the commit, so any failure, refusal, timeout or
 * cancellation before it leaves the old identity whole and the link reconnects with it (R3-1); after the commit the
 * NEW identity is finished, now or by [resumeSwap] at the next start (R3-2). A failure abandons the pending alias,
 * unless a commit names it, and gives [EnrolResult.Failed]. Any exception out of the handling ([caught], step
 * `handle`) is the same failure: the swap catches its own steps, so nothing current was written. [log] gets step
 * names and types only.
 */
internal class EnrolResultHandler(
    private val stores: EnrolStores,
    private val log: EnrolAnswerLog,
) {
    private val swap = IdentitySwap(stores.staged, stores.swapRecord, CurrentStores(stores), log)

    fun handle(
        payload: EnrolmentPayload.Parsed,
        key: EnrolmentKey,
        outcome: EnrolOutcome,
    ): EnrolResult {
        val result =
            caught(log, "handle") { settle(outcome, { abandon(key.alias) }) { store(payload, key, it) } }
                .getOrElse {
                    abandon(key.alias)
                    EnrolResult.Failed
                }
        log.code("enrol_result outcome=${result.javaClass.simpleName}")
        return result
    }

    /**
     * [DeviceKeys.abandon] under the caller catch rule: a throw is logged by its type and keeps the alias. An alias a
     * committed swap names, or any alias while the swap record cannot be read, is kept: the swap installs it.
     */
    fun abandon(alias: String) {
        val named = caught(log, "swap_peek") { stores.swapRecord.read()?.alias }
        if (named.isFailure || named.getOrNull() == alias) {
            log.code("enrol abandon kept committed")
            return
        }
        caught(log, "abandon") { stores.keys.abandon(alias) }
    }

    /**
     * The start-up check's failed branch: abandons [alias] (null: the marker could not be read, nothing to abandon).
     * The current token is never wiped here (T1.376a R3-1): an attempt writes nothing current before its commit.
     */
    fun abandonAfterRestart(alias: String?) {
        if (alias != null) abandon(alias)
    }

    /** At start, before the marker check: finishes a committed swap, drops an uncommitted one. */
    fun resumeSwap() {
        swap.resume()
    }

    private fun store(
        payload: EnrolmentPayload.Parsed,
        key: EnrolmentKey,
        issued: EnrolAnswer.Issued,
    ): EnrolResult {
        val cert = certificate(issued.certPem)
        val trust = trusted(payload)
        val failedStep =
            when {
                cert == null || !cert.publicKey.encoded.contentEquals(key.spkiDer()) -> StoreStep.CERT
                trust == null -> StoreStep.TRUST
                !armedCanary() -> StoreStep.CANARY
                !swapped(NewIdentity(key.alias, cert.encoded, Token(issued.token), trust)) -> StoreStep.SWAP
                else -> null
            } ?: return EnrolResult.Stored(issued.deviceId)
        log.code("enrol_store failed step=${failedStep.name.lowercase()}")
        return EnrolResult.Failed
    }

    /**
     * The swap; an unfinished one (committed, a step failed) is tried once more at once, else at the next start. A
     * finished one restarts the link side ([SwapLinks.startNew]: built from the new key, SEC-SPEC-02).
     */
    private fun swapped(new: NewIdentity): Boolean =
        when (swap.commit(new)) {
            IdentitySwap.Outcome.SWAPPED -> true
            IdentitySwap.Outcome.NOT_COMMITTED -> false
            IdentitySwap.Outcome.UNFINISHED -> swap.resume() == IdentitySwap.Outcome.SWAPPED
        }.also { if (it) stores.links.startNew() }

    /**
     * The canary before the token (SEC SF-3): `armCanary` throws when its `commit()` returned false. A
     * [CancellationException] (an `IllegalStateException`) is rethrown.
     */
    @Suppress("InstanceOfCheckForException") // reason: CancellationException extends IllegalStateException
    private fun armedCanary(): Boolean =
        try {
            stores.revoke.armCanary()
            true
        } catch (e: IllegalStateException) {
            if (e is CancellationException) throw e
            log.code("enrol_store canary error=${typeName(e)}")
            false
        }

    /** The trust record from the payload's origin and pins unchanged; null (before any write) when refused. */
    private fun trusted(payload: EnrolmentPayload.Parsed): TrustLoad.Trusted? =
        try {
            TrustLoad.Trusted(payload.origin, payload.pins)
        } catch (e: IllegalArgumentException) {
            log.code("enrol_store trust error=${typeName(e)}")
            null
        }

    private fun certificate(pem: String): X509Certificate? =
        try {
            val bytes = ByteArrayInputStream(pem.toByteArray(Charsets.US_ASCII))
            CertificateFactory.getInstance("X.509").generateCertificate(bytes) as? X509Certificate
        } catch (e: CertificateException) {
            log.code("enrol_store cert error=${typeName(e)}")
            null
        }
}
