// SPDX-License-Identifier: Apache-2.0
@file:Suppress("MatchingDeclarationName", "ktlint:standard:filename") // SpeechPulse.kt: the contract's file name

package app.hudcompanion.conversation

/**
 * The liveness of one provider stream (SPEECH-RESILIENCE G1): every [intervalMs] a Soniox ping goes out ([nextPing]);
 * a ping nobody answered (no frame of any kind from the provider since it left) when the next one is due makes the
 * stream [late]: the socket is dead without a close, as after a Wi-Fi to LTE switch. [heard] is called for every
 * provider frame, so the proof of life is a pong, a token frame or an error alike, and a pong never has to be parsed.
 * [intervalMs] 0 = off: never a ping, never late. Not thread-safe: the turn's one coroutine drives it.
 */
internal class StreamPulse(
    private val intervalMs: Long,
    openedAt: Long,
) {
    private var lastPingAt = openedAt
    private var unanswered = false
    private var nextId = 1

    /** The provider sent a frame: whatever was asked of it is answered. */
    fun heard() {
        unanswered = false
    }

    /** True when a ping is still unanswered at the time the next one is due. */
    fun late(now: Long): Boolean = intervalMs > 0 && unanswered && now - lastPingAt >= intervalMs

    /** The id of the ping due at [now], numbered from 1 (the call counts it as sent), or null when none is due. */
    fun nextPing(now: Long): Int? {
        if (intervalMs <= 0 || unanswered || now - lastPingAt < intervalMs) return null
        lastPingAt = now
        unanswered = true
        return nextId++
    }
}
