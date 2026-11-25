// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.audio.FakeLc3Decoder
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** One fake provider stream: what audio it got and when, and the words it sent back. */
internal class FakeSpeechStream(
    val key: SpeechKey,
    private val events: SpeechStreamEvents,
    private val clock: () -> Long,
    private val wordEvery: Int,
) : SpeechStream {
    val openedAt = clock()
    val pcm = mutableListOf<ByteArray>()
    var lastAudioAt = -1L
    var finished = false
    var cancelled = false
    var keepalives = mutableListOf<Long>()
    var endWhen: () -> Boolean = { false }
    var closeAt: Int = Int.MAX_VALUE

    /** SPEECH-RESILIENCE: the pings it got (ids), whether it answers them, and where it goes silent or errors. */
    val pings = mutableListOf<Int>()
    var answersPings = true
    var dropAt: Int = Int.MAX_VALUE
    var droppedAt = -1L
    var errorAt: Int = Int.MAX_VALUE
    var errorCode: Int = 503

    override fun audio(pcm: ByteArray): Boolean {
        if (finished || cancelled) return false
        this.pcm += pcm
        lastAudioAt = clock()
        if (this.pcm.size == dropAt) droppedAt = clock() // a silent drop: the socket takes audio, nothing comes back
        if (droppedAt < 0) {
            if (this.pcm.size % wordEvery == 0) events.frame(WORD_FRAME)
            if (endWhen()) events.frame(END_FRAME)
            if (this.pcm.size == closeAt) closeEarly()
            if (this.pcm.size == errorAt) events.frame("""{"error_code":$errorCode,"error_message":"x"}""")
        }
        return true
    }

    override fun finish() {
        finished = true
        if (droppedAt >= 0) return // a dead socket: no last finals, no close
        events.frame(WORD_FRAME) // the last final after the end of the audio still counts
        events.closed(NORMAL)
    }

    override fun cancel() {
        cancelled = true
    }

    /** The provider's keepalive: recorded with its time; nothing else changes. */
    override fun keepalive(): Boolean {
        if (finished || cancelled) return false
        keepalives += clock()
        return true
    }

    /** A Soniox ping: recorded; a live stream answers with a pong frame, a dropped one or a mute one does not. */
    override fun ping(id: Int): Boolean {
        if (finished || cancelled) return false
        pings += id
        if (answersPings && droppedAt < 0) events.frame("""{"type":"pong","id":$id}""")
        return true
    }

    /** The provider ends the stream by itself (its key ran out): nothing more is taken, no finish of ours. */
    private fun closeEarly() {
        cancelled = true
        events.closed(NORMAL)
    }

    companion object {
        const val NORMAL = 1000
        const val WORD_FRAME = """{"tokens":[{"text":" w","is_final":true}]}"""
        const val END_FRAME = """{"tokens":[{"text":"<end>","is_final":true}]}"""
    }
}

/** Keys and streams of a fake server + provider; every key allows [capMs] per stream, a grant takes [grantMs]. */
internal class FakeSpeechWorld(
    private val clock: () -> Long,
    private val capMs: Long = 45_000,
    private val grantMs: Long = 300,
    private val wordEvery: Int = 50,
) {
    val streams = mutableListOf<FakeSpeechStream>()
    val renewals = mutableListOf<Boolean>()
    var refuseAfter = Int.MAX_VALUE
    var endAtTotal = Int.MAX_VALUE
    var closeFirstAt = Int.MAX_VALUE
    var dropFirstAt = Int.MAX_VALUE
    var errorAt = Int.MAX_VALUE
    var errorStreams = 1 // how many of the first streams send the error frame at [errorAt]
    var errorCode = 503
    var answersPings = true

    val keys =
        SpeechKeys { renewal ->
            delay(grantMs)
            renewals += renewal
            if (renewals.size > refuseAfter) null else key(renewals.size)
        }

    val opener =
        SpeechStreams { key, start, events ->
            check(start.startsWith("{")) { "a start message first" }
            FakeSpeechStream(key, events, clock, wordEvery).also {
                it.endWhen = { streams.sumOf { s -> s.pcm.size } == endAtTotal }
                if (streams.isEmpty()) it.closeAt = closeFirstAt
                if (streams.isEmpty()) it.dropAt = dropFirstAt
                if (streams.size < errorStreams) it.errorAt = errorAt
                it.errorCode = errorCode
                it.answersPings = answersPings
                streams += it
            }
        }

    fun ports(
        timing: NativeAiTiming = NativeAiTiming(),
        trace: (String) -> Unit = {},
    ): SpeechPorts = SpeechPorts(keys, opener, { FakeLc3Decoder() }, NativeAiEnv(clock, trace, timings = { timing }))

    /** The words every stream sent (one word per [wordEvery] PCM frames, plus one at its finish). */
    fun wordsSent(): Int = streams.sumOf { it.pcm.size / wordEvery + if (it.finished) 1 else 0 }

    private fun key(n: Int) = SpeechKey(ulid(n), "wss://stt.example.com/ws", "tok-$n", capMs, "stt-rt-v6")

    companion object {
        fun ulid(n: Int): String = "01J" + n.toString().padStart(23, '0')

        /** [count] glasses packets of 205 B (5 LC3 frames + 5 B tail), one every [gapMs]; frame byte 0 = packet n. */
        fun packets(
            count: Int,
            gapMs: Long = 100,
        ): Flow<ByteArray> =
            flow {
                repeat(count) { n ->
                    delay(gapMs)
                    emit(ByteArray(205) { (n and 0x7F).toByte() })
                }
            }
    }
}
