// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.VoiceGrantResult
import app.hudcompanion.protocol.generated.VoiceTokenRefusedReason
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** SPEECH-RESILIENCE G3: a key request that timed out or found no link is tried again, with a backoff. */
@OptIn(ExperimentalCoroutinesApi::class)
class KeyRetryTest {
    private val lines = mutableListOf<String>()
    private var attempts = 0

    /** Asks under [policy]; the first [n] answers are [first], every later one [then]. */
    private suspend fun ask(
        policy: KeyRetryPolicy = KeyRetryPolicy(),
        n: Int = Int.MAX_VALUE,
        first: VoiceGrantResult = VoiceGrantResult.Timeout,
        then: VoiceGrantResult = NOT_USED,
    ): VoiceGrantResult =
        requestWithRetry(policy, { lines += it }) {
            attempts++
            if (attempts <= n) first else then
        }

    @Test
    fun `a timeout is tried again after 0_5, 1 and 2 s and then the last answer stands`() =
        runTest {
            val result = ask()

            assertEquals(VoiceGrantResult.Timeout, result, "the caller's own line then names the timeout")
            assertEquals(4, attempts, "the first try and three retries")
            assertEquals(3_500L, currentTime, "0.5 + 1 + 2 s of backoff")
            assertEquals(
                listOf(
                    "voice: key_retry n=1 after=timeout wait_ms=500",
                    "voice: key_retry n=2 after=timeout wait_ms=1000",
                    "voice: key_retry n=3 after=timeout wait_ms=2000",
                ),
                lines,
            )
        }

    @Test
    fun `an answer after two timeouts stops the retries`() =
        runTest {
            val result = ask(n = 2, then = REFUSED)

            assertEquals(REFUSED, result)
            assertEquals(3, attempts)
            assertEquals(1_500L, currentTime, "0.5 + 1 s")
        }

    @Test
    fun `no link right now is tried again like a timeout`() =
        runTest {
            val result = ask(n = 1, first = VoiceGrantResult.Offline, then = REFUSED)

            assertEquals(REFUSED, result)
            assertEquals(2, attempts)
            assertEquals(listOf("voice: key_retry n=1 after=offline wait_ms=500"), lines)
        }

    @Test
    fun `a refusal and a revocation are the server's decision and are asked once`() =
        runTest {
            listOf(REFUSED, VoiceGrantResult.Revoked).forEach { answer ->
                attempts = 0
                assertEquals(answer, ask(first = answer), "$answer")
                assertEquals(1, attempts, "$answer")
            }
            assertEquals(0L, currentTime)
            assertEquals(emptyList<String>(), lines)
        }

    @Test
    fun `the retries and the backoff are the settings, 0 retries asks once`() =
        runTest {
            ask(KeyRetryPolicy(retries = 2, backoffMs = 100))
            assertEquals(3, attempts)
            assertEquals(300L, currentTime, "100 + 200 ms")

            attempts = 0
            ask(KeyRetryPolicy(retries = 0))
            assertEquals(1, attempts, "retries 0: the first answer stands")
        }

    private companion object {
        val REFUSED = VoiceGrantResult.Refused(VoiceTokenRefusedReason.CAP_REACHED)
        val NOT_USED = VoiceGrantResult.Revoked
    }
}
