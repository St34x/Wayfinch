// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.audio.Lc3Decoder
import app.hudcompanion.audio.Lc3Packets
import app.hudcompanion.audio.stt.FillerFilter

/**
 * One speech key of a turn as the server granted it (`voice.token` grant). [capMs] is the provider's limit for ONE
 * stream opened with this key (Soniox `max_session_duration_seconds`), not a limit of the turn: [RenewingSpeech] opens
 * the next stream with a fresh key before it runs out. [token] is the temporary key; it is never logged (a data class
 * for the parameter rule of ENGINEERING.md section 2; its [toString] still leaves the key and the endpoint out).
 */
internal data class SpeechKey(
    val sessionId: String,
    val endpoint: String,
    val token: String,
    val capMs: Long,
    val model: String,
) {
    override fun toString(): String = "SpeechKey(sessionId=$sessionId, capMs=$capMs)"
}

/** The server's grants: a fresh key ([renewal] = a later key of the same turn), or null (refused, offline). */
internal fun interface SpeechKeys {
    suspend fun next(renewal: Boolean): SpeechKey?
}

/** What one open stream reports, from any thread: a provider text frame, or its close (code, 1000 = normal). */
internal interface SpeechStreamEvents {
    fun frame(text: String)

    fun closed(code: Int)
}

/** One open provider stream: PCM in (false = it did not leave), [finish] = end of audio (finals follow), [cancel]. */
internal interface SpeechStream {
    fun audio(pcm: ByteArray): Boolean

    fun finish()

    fun cancel()

    /** Keeps the stream open while no audio goes (Soniox `{"type":"keepalive"}`); false = it did not leave. */
    fun keepalive(): Boolean

    /** A Soniox liveness ping with this id (`{"type":"ping","id":n}`); false = it did not leave. */
    fun ping(id: Int): Boolean
}

/**
 * The one place a noise filter sits between the decoded PCM and the speech provider (operator 2026-11-18). [offer]
 * takes one decoded PCM frame (10 ms) and returns the frames that go to the provider now, in order: none while it holds
 * audio back, or more than one when frames it held (a pre-roll) go out with this one. [passThroughGate] passes every
 * frame; the voice-activity detector the team picks (a proven library or port, not hand-written) plugs in here through
 * [SpeechPorts.gate]. One gate per window: asked once when the window's speech stream starts.
 */
internal fun interface SpeechGate {
    fun offer(pcm: ByteArray): List<ByteArray>
}

/** The default gate: every frame goes to the provider at once (the behaviour before the gate seam). */
internal val passThroughGate: SpeechGate = SpeechGate { listOf(it) }

/** Opens one stream with [key] and the start message [start]; null when it cannot be opened at all. */
internal fun interface SpeechStreams {
    fun open(
        key: SpeechKey,
        start: String,
        events: SpeechStreamEvents,
    ): SpeechStream?
}

/**
 * The frame source of one turn (the seam of [RenewingSpeech]): one input packet in, its 16 kHz s16le mono PCM frames
 * out, in order; a null frame could not be decoded (it is skipped and counted). [Lc3Frames] decodes the glasses' LC3
 * packets; [PcmFrames] passes the phone microphone's PCM as it comes. Closed when the turn ends.
 */
internal interface SpeechFrames : AutoCloseable {
    fun pcm(packet: ByteArray): List<ByteArray?>
}

/** The glasses' source: LC3 packets cut into frames and decoded by [decoder]. */
internal class Lc3Frames(
    private val decoder: Lc3Decoder,
) : SpeechFrames {
    private val packets = Lc3Packets()

    override fun pcm(packet: ByteArray): List<ByteArray?> = packets.frames(packet).map(decoder::decode)

    override fun close() = decoder.close()
}

/** The phone microphone's source: its reads already are PCM in the provider's format, so each passes as one frame. */
internal object PcmFrames : SpeechFrames {
    override fun pcm(packet: ByteArray): List<ByteArray?> = listOf(packet)

    override fun close() = Unit
}

/**
 * What [RenewingSpeech] runs on: keys, streams, a fresh LC3 decoder per turn, and the session's [env] for the clock
 * (ms) and the trace sink.
 */
internal class SpeechPorts(
    val keys: SpeechKeys,
    val streams: SpeechStreams,
    val decoder: () -> Lc3Decoder?,
    private val env: NativeAiEnv,
) {
    val clock: () -> Long get() = env.clock
    val trace: (String) -> Unit get() = env.trace

    /** The frame source of the next turn: the glasses' LC3 through [decoder] by default; null fails the turn. */
    var frames: () -> SpeechFrames? = { decoder()?.let(::Lc3Frames) }

    /** A new key is asked for this long before the running stream's [SpeechKey.capMs] is reached. */
    var renewLeadMs: Long = RENEW_LEAD_MS

    /** The filler filter for the stream about to open (asked once per stream); null leaves the words as they come. */
    var fillers: () -> FillerFilter? = { null }

    /** The noise gate of the window's speech stream (asked once per window); [passThroughGate] by default. */
    var gate: () -> SpeechGate = { passThroughGate }

    /** While the gate holds audio back, a keepalive goes to the open stream this often (`voice.stt_keepalive_ms`). */
    val sttKeepaliveMs: Long get() = env.timing.sttKeepaliveMs

    /** The ping interval of the open stream (`voice.stt_ping_ms`, 0 = off). */
    val sttPingMs: Long get() = env.timing.sttPingMs

    /** How many recoverable provider errors in a row renew the stream (`voice.stt_renew_limit`, 0 = no limit). */
    val sttRenewLimit: Int get() = env.timing.sttRenewLimit

    companion object {
        /**
         * Covers the grant round trip and the stream open, with room to spare. The lane waits up to
         * `voice.key_wait_ms` (default 10 s); a key later than the lead leaves the PCM held in RAM until it comes.
         */
        const val RENEW_LEAD_MS = 8_000L
    }
}
