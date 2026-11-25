// SPDX-License-Identifier: Apache-2.0
@file:Suppress("MatchingDeclarationName", "ktlint:standard:filename") // KeyRetry.kt: the contract's file name

package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.VoiceGrantResult
import kotlinx.coroutines.delay

/**
 * How a speech key request is tried again (SPEECH-RESILIENCE G3, settings `voice.stt_retries` and
 * `voice.stt_retry_backoff_ms`): [retries] more tries after the first, the n-th after [backoffMs] doubled n-1 times
 * (3 retries at 500 ms: 0.5, 1 and 2 s). [retries] 0 = the first answer stands.
 */
internal data class KeyRetryPolicy(
    val retries: Int = 3,
    val backoffMs: Long = 500,
) {
    /** The wait before retry number [n] (1 = the first retry). */
    fun waitMs(n: Int): Long = backoffMs shl (n - 1)
}

/** The retry policy of the timings the settings say now (`voice.stt_retries`, `voice.stt_retry_backoff_ms`). */
internal fun NativeAiTiming.keyRetry(): KeyRetryPolicy =
    KeyRetryPolicy(retries = sttRetries, backoffMs = sttRetryBackoffMs)

/**
 * Asks with [attempt] and, while the answer is one the next try can change (no answer in time, or no link right now),
 * asks again after the policy's wait, up to [KeyRetryPolicy.retries] more times. A server's refusal (its reason is a
 * decision), a revocation and a grant are never tried again. One trace line per retry: its number, why and the wait,
 * never a token. The last answer is returned, so the caller's own refusal line names the true reason.
 */
internal suspend fun requestWithRetry(
    policy: KeyRetryPolicy,
    trace: (String) -> Unit,
    attempt: suspend () -> VoiceGrantResult,
): VoiceGrantResult {
    var result = attempt()
    var n = 1
    while (n <= policy.retries && (result == VoiceGrantResult.Timeout || result == VoiceGrantResult.Offline)) {
        val wait = policy.waitMs(n)
        val why = if (result == VoiceGrantResult.Timeout) "timeout" else "offline"
        trace("voice: key_retry n=$n after=$why wait_ms=$wait")
        delay(wait)
        result = attempt()
        n++
    }
    return result
}
