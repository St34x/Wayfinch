// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.glasses.gate.NativeAiEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent

/** A frame the fake glasses took, with the virtual time it left at. */
internal data class SentFrame(
    val at: Long,
    val hex: String,
)

internal fun hex(frame: ByteArray): String = frame.joinToString("") { "%02x".format(it) }

/**
 * The hex of a `0x07` frame with its magic (field 2, a varint right after field 1) replaced by `mm`: every frame gets
 * a fresh magic (T1.461), so tests compare the rest of the bytes with [bare] and the magics on their own ([magicOf]).
 */
internal fun bare(hex: String): String {
    val (start, end) = magicSpan(hex)
    return hex.substring(0, start) + "mm" + hex.substring(end)
}

/** The magic (field 2) of a `0x07` frame in hex. */
internal fun magicOf(hex: String): Int {
    val (start, end) = magicSpan(hex)
    var value = 0
    for ((index, at) in (start until end step 2).withIndex()) {
        value = value or ((hex.substring(at, at + 2).toInt(16) and 0x7F) shl (7 * index))
    }
    return value
}

/** Where the magic varint sits in [hex] (after `08 <cmd varint> 10`), as hex offsets [start, end). */
private fun magicSpan(hex: String): Pair<Int, Int> {
    var at = 2
    while (hex.substring(at, at + 2).toInt(16) and 0x80 != 0) at += 2
    at += 2
    check(hex.substring(at, at + 2) == "10") { "no magic field in $hex" }
    val start = at + 2
    var end = start
    while (hex.substring(end, end + 2).toInt(16) and 0x80 != 0) end += 2
    return start to end + 2
}

/** The bare form ([bare]) of a frame the test builds, with the time it should leave at. */
internal fun shape(
    at: Long,
    frame: ByteArray,
): Pair<Long, String> = at to bare(hex(frame))

/** The message of the exception a throwing glasses port raises: it must never show up in a trace or a frame. */
internal const val PORT_MESSAGE = "port-secret-message"

internal fun sent(
    at: Long,
    frame: ByteArray,
) = SentFrame(at, hex(frame))

/**
 * The fake driver of the native AI session on virtual time: it records every frame, counts the audio collectors (the
 * mic being armed) and lets the test play the speech provider and the agent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class NativeAiRig(
    private val test: TestScope,
    private val timing: NativeAiTiming = NativeAiTiming(),
) {
    val frames = mutableListOf<SentFrame>()

    /** What the session told the glasses port about the window (the 0xE0:12 window heartbeat follows it). */
    val windows = mutableListOf<Boolean>()
    val traces = mutableListOf<String>()
    val questions = mutableListOf<String>()
    val mic = MicLease()
    val stt = MutableSharedFlow<SttEvent>(extraBufferCapacity = 1024)
    val sttFailure = CompletableDeferred<Throwable>()
    var linkUp = true

    /** A glasses port that throws (with a message) on each frame whose hex this accepts; nothing is recorded then. */
    var throwOn: (String) -> Boolean = { false }

    /** What a throwing glasses port throws: an Exception by default (a port bug), an Error for the worst case. */
    var failure: () -> Throwable = { IllegalStateException(PORT_MESSAGE) }
    var agentDelayMs = 0L
    var agent: suspend (String) -> String = { "answer" }
    var audioActive = 0
    var audioMax = 0

    /**
     * The session scope is a child of the test's `backgroundScope`, so runTest cancels it when the body ends, also when
     * an assertion threw before the last line ([close]): the session's 2 s heartbeat would otherwise loop on the shared
     * scheduler for ever. The SupervisorJob keeps one failed child from cancelling its siblings, as in the app.
     */
    val scope =
        test.backgroundScope.coroutineContext.let { background ->
            CoroutineScope(background + SupervisorJob(background.job) + StandardTestDispatcher(test.testScheduler))
        }

    private val audio =
        NativeAiAudio {
            flow {
                audioActive++
                audioMax = maxOf(audioMax, audioActive)
                try {
                    awaitCancellation()
                } finally {
                    audioActive--
                }
            }
        }
    private val speech =
        NativeAiSpeech { packets ->
            channelFlow {
                launch { packets.collect { } }
                launch { throw sttFailure.await() }
                stt.collect { send(it) }
            }
        }
    private val ports =
        NativeAiPorts(
            glasses =
                object : NativeAiGlasses {
                    override fun send(frame: ByteArray): Boolean {
                        if (throwOn(hex(frame))) throw failure()
                        if (linkUp) frames += SentFrame(test.currentTime, hex(frame))
                        return linkUp
                    }

                    override fun window(open: Boolean) {
                        windows += open
                    }
                },
            audio = audio,
            speech = speech,
            agent =
                NativeAiAgent {
                    questions += it
                    delay(agentDelayMs)
                    agent(it)
                },
        )
    val session = NativeAiSession(ports, NativeAiEnv({ test.currentTime }, { traces += it }, mic) { timing }, scope)

    /** The frames in their bare form ([bare]) with their times. */
    val shapes: List<Pair<Long, String>> get() = frames.map { it.at to bare(it.hex) }

    /** The magic of every frame, in order. */
    val magics: List<Int> get() = frames.map { magicOf(it.hex) }

    /** Moves virtual time by [ms] and runs what became due (also what is due exactly at the end). */
    fun advance(ms: Long) {
        test.advanceTimeBy(ms)
        test.runCurrent()
    }

    fun advanceTo(at: Long) = advance(at - test.currentTime)

    /** Words and end of utterance as the speech provider sends them. */
    fun say(text: String) {
        stt.tryEmit(SttEvent.Words(text))
        test.runCurrent()
    }

    fun endUtterance() {
        stt.tryEmit(SttEvent.EndOfUtterance)
        test.runCurrent()
    }

    /** "Hey Even": the glasses' WAKE_UP with [magic]; the turn then listens. */
    fun wake(magic: Int = MAGIC) {
        session.onEvent(NativeAiEvent.WakeUp(magic))
        test.runCurrent()
    }

    val now: Long get() = test.currentTime

    /** Child jobs of the session scope: none after the session ended. */
    val jobsLeft: Int
        get() {
            val job = scope.coroutineContext.job
            return job.children.count()
        }

    fun close() = scope.cancel()

    companion object {
        /** The magic of the rig's WAKE_UP; no frame of the phone echoes it (T1.461: a fresh magic per frame). */
        const val MAGIC = 0x55
    }
}
