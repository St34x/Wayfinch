// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.audio.stt.FillerFilter
import app.hudcompanion.audio.stt.SonioxStreamParams
import app.hudcompanion.audio.stt.SttAssembly
import app.hudcompanion.audio.stt.SttFailure
import app.hudcompanion.audio.stt.SttStreamException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import app.hudcompanion.audio.stt.SttEvent as SonioxEvent

/**
 * The speech port of the native AI session (T1.452): glasses LC3 packets -> PCM -> Soniox, with NO limit on how long
 * he speaks. One turn runs over as many provider streams as it needs: [SpeechPorts.renewLeadMs] before the running
 * stream reaches its key's [SpeechKey.capMs], a fresh key is asked from the server (`voice.session`, followUp) and,
 * once it is there, the next PCM frame goes to a new stream while the old one is finished (its last finals still
 * count). If a stream closes early (key expiry, provider close), the PCM is held in RAM and handed to the next stream
 * as soon as a new key opened it, so no audio is lost. Every PCM frame goes to exactly one stream.
 *
 * The words of the turn are the words of every stream in order. Only the running stream's end of utterance ends the
 * turn (the session's pause rule); a finished stream's end is ours, not his. A refused key, a stream that cannot be
 * opened, a refused upgrade (HTTP 300-599, its status on the exception), a provider error frame or a revocation close
 * fails the turn with
 * [NativeAiFailure.SPEECH]; no frame source ([SpeechPorts.frames]: the glasses' LC3 decoder by default, the phone
 * microphone's PCM for a dictation) also fails it. Every decoded frame passes the window's [SpeechGate] first
 * (pass-through by default); while it holds audio back the open stream gets a keepalive every
 * [SpeechPorts.sttKeepaliveMs]. Trace lines carry counts, sizes and timings only, never a word or a key; `speech: end`
 * gives the PCM bytes the window sent to the provider and the keepalives.
 */
internal class RenewingSpeech(
    private val ports: SpeechPorts,
) : NativeAiSpeech {
    override fun transcribe(audio: Flow<ByteArray>): Flow<SttEvent> =
        channelFlow {
            val decoder = ports.frames() ?: ports.fail("speech: no lc3 decoder")
            val run = SpeechRun(ports, this, decoder)
            try {
                launch {
                    audio.collect { run.inbox.send(SpeechInput.Audio(it)) }
                    run.inbox.send(SpeechInput.AudioEnd)
                }
                run.start()
                for (input in run.inbox) {
                    for (event in run.handle(input)) send(event)
                    if (run.done) break // the mic ended: the last finals of every stream were read
                }
            } finally {
                run.end()
                decoder.close()
            }
        }
}

/** Traces why (no word, no key) and fails the turn with the speech error screen; [httpStatus] of a refused upgrade. */
private fun SpeechPorts.fail(
    line: String,
    httpStatus: Int? = null,
): Nothing {
    trace(line)
    throw NativeAiException(NativeAiFailure.SPEECH, httpStatus)
}

/** One `decode_err` line per this many refused LC3 frames (and at the first). */
private const val DECODE_ERR_EVERY = 50L

internal sealed interface SpeechInput {
    class Audio(
        val packet: ByteArray,
    ) : SpeechInput

    data object AudioEnd : SpeechInput

    class Key(
        val key: SpeechKey?,
    ) : SpeechInput

    class Frame(
        val segment: SpeechSegment,
        val text: String,
    ) : SpeechInput

    class Closed(
        val segment: SpeechSegment,
        val code: Int,
    ) : SpeechInput
}

/**
 * One provider stream of the turn and the words it gave: [said] = its finished utterances (each ended by the
 * provider's end token, after which its assembly starts the next utterance empty), [words] = the running one.
 */
internal class SpeechSegment(
    val key: SpeechKey,
    val openedAt: Long,
    fillers: FillerFilter? = null,
    pingMs: Long = 0,
) {
    val assembly = SttAssembly(SonioxStreamParams(key.model), fillers)
    val pulse = StreamPulse(pingMs, openedAt)
    var stream: SpeechStream? = null
    var said: String = ""
    var words: String = ""
    var settled: String = ""
    var pcmFrames: Long = 0

    /** Everything this stream heard in the turn, in order. */
    fun text(): String = listOf(said, words).filter { it.isNotBlank() }.joinToString(" ")

    /** The running utterance ended: its words join [said]. */
    fun endUtterance() {
        said = text()
        words = ""
        settled = ""
    }
}

/** The final part of a stream's [SpeechSegment.text]: the ended utterances and the running one's final tokens. */
private fun SpeechSegment.settledText(): String = listOf(said, settled).filter { it.isNotBlank() }.joinToString(" ")

/** The state of one turn; every input is handled on the flow's coroutine, in order. */
@Suppress("TooManyFunctions") // reason: one function per input kind and per audio step (gate, keepalive, forward)
private class SpeechRun(
    private val ports: SpeechPorts,
    private val out: ProducerScope<SttEvent>,
    private val decoder: SpeechFrames,
) {
    val inbox = Channel<SpeechInput>(Channel.UNLIMITED)
    private val segments = mutableListOf<SpeechSegment>()
    private val held = ArrayDeque<ByteArray>()
    private val gate = ports.gate()
    private val keepaliveMs = ports.sttKeepaliveMs
    private var current: SpeechSegment? = null
    private var asking = false
    private var audioEnded = false
    private var decodeErrors = 0L
    private var errorRun = 0

    /** PCM bytes that reached a provider stream in this window, the keepalives sent, the time of the last of either. */
    private var bytes = 0L
    private var keepalives = 0
    private var lastSentAt = 0L

    private fun fail(line: String): Nothing = ports.fail(line)

    /** The mic ended and every stream gave its last finals: the flow ends. */
    val done: Boolean get() = audioEnded && segments.none { it.stream != null }

    fun start() = ask(renewal = false)

    /** One input, handled in order; the turn's events it gave (the flow sends them). */
    fun handle(input: SpeechInput): List<SttEvent> {
        when (input) {
            is SpeechInput.Audio -> audio(input.packet)
            SpeechInput.AudioEnd -> audioEnded = true.also { current?.stream?.finish() }
            is SpeechInput.Key -> opened(input.key)
            is SpeechInput.Frame -> return frame(input.segment, input.text)
            is SpeechInput.Closed -> closed(input.segment, input.code)
        }
        return emptyList()
    }

    fun end() {
        segments.forEach { it.stream?.cancel() }
        held.clear()
        ports.trace(
            "speech: end streams=${segments.size} frames=${segments.sumOf { it.pcmFrames }} bytes=$bytes " +
                "keepalives=$keepalives decode_err=$decodeErrors",
        )
        val removed = segments.mapNotNull { it.assembly.removed } // the turn's final text: counts, never words
        if (removed.isNotEmpty()) ports.trace("voice: fillers removed=${removed.sum()}")
    }

    /**
     * One packet of the one arm the mic tap chose (T1.461: copies are dropped per arm by counter in the driver). Every
     * decoded frame passes the window's [SpeechGate]; when it holds audio back, the open stream gets a keepalive.
     */
    private fun audio(packet: ByteArray) {
        var holding = false
        for (pcm in decoder.pcm(packet)) {
            if (pcm != null) {
                val passed = gate.offer(pcm)
                if (passed.isEmpty()) holding = true
                passed.forEach(::forward)
            } else if (++decodeErrors == 1L || decodeErrors % DECODE_ERR_EVERY == 0L) {
                ports.trace("speech: decode_err n=$decodeErrors") // the first and every 50th refused LC3 frame
            }
        }
        if (holding) keepAlive()
        pulse()
        val running = current ?: return
        val due = ports.clock() - running.openedAt >= running.key.capMs - ports.renewLeadMs
        if (due && !asking) ask(renewal = true)
    }

    /**
     * G1: the running stream gets its Soniox ping when one is due; a ping nobody answered by the time the next is due
     * means the socket is dead without a close (a Wi-Fi to LTE switch): the stream is cancelled and handled as an
     * early close, so the existing path asks a new key and hands the held audio to the next stream.
     */
    private fun pulse() {
        val running = current ?: return
        val stream = running.stream ?: return
        val now = ports.clock()
        if (running.pulse.late(now)) {
            ports.trace("speech: pong late streams=${segments.size}")
            stream.cancel()
            closed(running, STALLED_CLOSE)
        } else {
            running.pulse.nextPing(now)?.let { id ->
                val sent = stream.ping(id)
                if (sent && id == 1) ports.trace("speech: ping every_ms=${ports.sttPingMs}") // once per stream
            }
        }
    }

    /** Soniox ends a stream with no audio for 20 s (408): a keepalive at least every [keepaliveMs] while held back. */
    private fun keepAlive() {
        val stream = current?.stream ?: return
        if (held.isNotEmpty() || ports.clock() - lastSentAt < keepaliveMs) return
        if (stream.keepalive()) keepalives++
        lastSentAt = ports.clock()
    }

    /** One PCM frame to the running stream, or held while none is open or older held frames wait. */
    private fun forward(pcm: ByteArray) {
        val live = current?.takeIf { held.isEmpty() }
        val stream = live?.stream
        if (live != null && stream != null && stream.audio(pcm)) sent(live, pcm) else held.addLast(pcm)
    }

    private fun sent(
        segment: SpeechSegment,
        pcm: ByteArray,
    ) {
        segment.pcmFrames++
        bytes += pcm.size
        lastSentAt = ports.clock()
    }

    private fun ask(renewal: Boolean) {
        asking = true
        ports.trace("speech: key asked renewal=$renewal streams=${segments.size}")
        out.launch { inbox.send(SpeechInput.Key(ports.keys.next(renewal))) }
    }

    private fun opened(key: SpeechKey?) {
        asking = false
        if (audioEnded) return // the mic ended while the key was asked: no new stream
        key ?: fail("speech: key refused")
        val segment = SpeechSegment(key, ports.clock(), ports.fillers(), ports.sttPingMs)
        val events =
            object : SpeechStreamEvents {
                override fun frame(text: String) {
                    inbox.trySend(SpeechInput.Frame(segment, text))
                }

                override fun closed(code: Int) {
                    inbox.trySend(SpeechInput.Closed(segment, code))
                }
            }
        val stream = ports.streams.open(key, segment.assembly.start(), events) ?: fail("speech: open failed")
        segment.stream = stream
        current?.stream?.finish() // the old stream ends its audio here: its last finals still arrive
        current = segment
        segments += segment
        while (held.isNotEmpty() && stream.audio(held.first())) {
            sent(segment, held.removeFirst())
        }
        if (segment.pcmFrames == 0L) lastSentAt = ports.clock() // a fresh stream counts its keepalive time from here
        ports.trace("speech: stream open n=${segments.size} capMs=${key.capMs} flushed=${segment.pcmFrames}")
        ports.trace("speech: stt_open n=${segments.size}")
    }

    /** The turn's events of one provider frame, in order (the loop sends them). */
    private fun frame(
        segment: SpeechSegment,
        text: String,
    ): List<SttEvent> {
        segment.pulse.heard() // any frame, a pong too, shows the socket alive
        val events =
            try {
                segment.assembly.accept(text)
            } catch (e: SttStreamException) {
                // G2: 408 and 5xx: the stream failed, not the request; renew it (renew limit 0 = no limit)
                val limit = ports.sttRenewLimit
                if (!e.recoverable || (++errorRun > limit && limit > 0)) {
                    fail("speech: provider error failure=${e.failure.name.lowercase()} code=${e.providerCode}")
                }
                ports.trace("speech: provider error recoverable code=${e.providerCode} n=$errorRun")
                segment.stream?.cancel()
                closed(segment, STALLED_CLOSE)
                return emptyList()
            }
        return events.mapNotNull { event ->
            when (event) {
                is SonioxEvent.Words -> {
                    errorRun = 0 // the stream speaks again: the next error counts from one
                    segment.words = event.text
                    segment.settled = segment.assembly.settled
                    val said = segments.map { it.text() }.filter { it.isNotBlank() }.joinToString(" ")
                    SttEvent.Words(said, segments.map { it.settledText() }.filter { it.isNotBlank() }.joinToString(" "))
                }

                SonioxEvent.EndOfUtterance -> {
                    segment.endUtterance() // the turn keeps every utterance; the stream's next one starts empty
                    SttEvent.EndOfUtterance.takeIf { segment === current }
                }
            }
        }
    }

    private fun closed(
        segment: SpeechSegment,
        code: Int,
    ) {
        segment.stream = null
        ports.trace("speech: stream closed code=$code current=${segment === current}")
        ports.trace("speech: stt_close code=$code failure=${SttFailure.forClose(code)?.name?.lowercase() ?: "none"}")
        if (SttFailure.forClose(code) == SttFailure.REVOKED) fail("speech: revoked")
        // a refused upgrade (HTTP 300-599: a redirect is never followed, a 4xx or 5xx refuses): a new key would meet
        // the same answer, so the turn ends with that status (no mint loop)
        if (code in HTTP_REFUSED_FIRST..HTTP_REFUSED_LAST) {
            ports.fail("speech: provider error failure=speech code=$code", httpStatus = code)
        }
        if (segment === current && !asking && !audioEnded) ask(renewal = true) // early close: PCM held
    }
}

/** HTTP statuses of a refused upgrade (3xx, 4xx, 5xx); close codes start at 1000, so the two never overlap. */
private const val HTTP_REFUSED_FIRST = 300
private const val HTTP_REFUSED_LAST = 599

/** The close code of a stream we ended ourselves (a late pong, a recoverable error): OkHttp's 1006 of a dead socket. */
private const val STALLED_CLOSE = 1006
