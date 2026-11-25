// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.weather.AskPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/** The phone mic of a test: counts how often it was armed and released, emits 10 ms of PCM every 10 ms. */
internal class FakeDictationRecorder : DictationRecorder {
    var started = 0
    var released = 0
    var bytes = 0L

    override fun packets(): Flow<ByteArray> =
        flow {
            started++
            while (true) {
                delay(FRAME_MS)
                bytes += FRAME_BYTES
                emit(ByteArray(FRAME_BYTES))
            }
        }

    override fun release() {
        released++
    }

    companion object {
        const val FRAME_MS = 10L
        const val FRAME_BYTES = 320
    }
}

/** A speech provider the test drives: [say] sends words, [fail] fails the running stream; counts open streams. */
internal class ScriptedDictationSpeech : NativeAiSpeech {
    private val events = Channel<SttEvent>(Channel.UNLIMITED)
    var calls = 0
    var open = 0
    var maxOpen = 0
    var pcm = 0L

    override fun transcribe(audio: Flow<ByteArray>): Flow<SttEvent> =
        channelFlow {
            calls++
            open++
            maxOpen = maxOf(maxOpen, open)
            try {
                launch { audio.collect { pcm += it.size } }
                for (event in events) send(event)
            } finally {
                open--
            }
        }

    fun say(text: String) = events.trySend(SttEvent.Words(text))

    fun pause() = events.trySend(SttEvent.EndOfUtterance)

    fun fail(httpStatus: Int? = null) = events.close(NativeAiException(NativeAiFailure.SPEECH, httpStatus))
}

/** The composer field of a test; every change (ours and his) is reported, as the platform's text watcher does. */
internal class FakeDictationField(
    var value: String = "",
    override var cursor: Int? = null,
) : DictationField {
    var onEdit: () -> Unit = {}
    override val text: String get() = value

    override fun replace(
        start: Int,
        end: Int,
        words: String,
    ) {
        value = value.substring(0, start) + words + value.substring(end)
        onEdit()
    }

    /** His own typing at the end. */
    fun type(more: String) {
        value += more
        onEdit()
    }
}

/** The permission side of a test: what Android would answer, and what a tap asked for. */
internal class FakeMicAsk(
    var grant: Boolean = true,
    override var asked: Boolean = false,
    var showAgain: Boolean = false,
) : AskPort {
    override val packageName: String = "app.example.dictation"
    val requests = mutableListOf<Int>()
    val opened = mutableListOf<String>()

    override fun granted() = grant

    override fun rationale() = showAgain

    override fun request(code: Int) {
        requests += code
    }

    override fun start(
        action: String,
        data: String,
    ) {
        opened += data
    }
}

/** One dictation with fakes all round; the mic lease is shared so a glasses turn can hold it. */
internal class DictationRig(
    scope: CoroutineScope,
    clock: () -> Long,
) {
    val lines = mutableListOf<String>()
    val mic = MicLease()
    val recorder = FakeDictationRecorder()
    val speech = ScriptedDictationSpeech()
    val ask = FakeMicAsk()
    val field = FakeDictationField()
    var ready = true
    var silenceMs = 0L
    val dictation: PhoneDictation

    init {
        val ports = DictationPorts(recorder, speech, ask, field)
        ports.ready = { ready }
        ports.silenceMs = { silenceMs }
        dictation = PhoneDictation(ports, NativeAiEnv(clock, { lines += it }, mic), scope)
        field.onEdit = { dictation.edited() }
    }
}
