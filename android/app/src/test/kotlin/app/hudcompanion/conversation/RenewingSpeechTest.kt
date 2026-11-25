// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.audio.FakeLc3Decoder
import app.hudcompanion.audio.stt.FillerFilter
import app.hudcompanion.audio.stt.FillerTables
import app.hudcompanion.glasses.gate.NativeAiEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.452: a turn has no length limit; keys are renewed while he speaks and no audio is lost on a switch. */
@OptIn(ExperimentalCoroutinesApi::class)
class RenewingSpeechTest {
    @Test
    fun `ten minutes of continuous speech run over renewed keys with no audio lost and no stream past its cap`() =
        runTest {
            val world = FakeSpeechWorld({ currentTime })
            val events = RenewingSpeech(world.ports()).transcribe(FakeSpeechWorld.packets(TEN_MIN_PACKETS)).toList()

            assertTrue(currentTime >= TEN_MIN_MS, "the fake clock ran ten minutes: $currentTime")
            assertEquals(
                TEN_MIN_PACKETS * FRAMES,
                world.streams.sumOf { it.pcm.size },
                "every PCM frame reached a stream",
            )
            world.streams.forEach { s ->
                assertTrue(s.lastAudioAt - s.openedAt < s.key.capMs, "a stream got audio past its key's cap")
            }
            assertEquals(false, world.renewals.first())
            assertTrue(world.renewals.drop(1).all { it } && world.renewals.size >= TEN_MIN_MS / CAP_MS, "renewals")
            assertTrue(world.streams.dropLast(1).all { it.finished }, "every old stream was finished, not cut")
            val last = events.filterIsInstance<SttEvent.Words>().last().text
            assertEquals(world.wordsSent(), last.split(" ").count { it == "w" }, "the words of every stream are kept")
            assertTrue(events.none { it == SttEvent.EndOfUtterance }, "a key switch is never his end of utterance")
        }

    @Test
    fun `twenty minutes on short metered keys run back to back with no audio lost and no gap`() =
        runTest {
            val world = FakeSpeechWorld({ currentTime }, capMs = METERED_CAP_MS)
            RenewingSpeech(world.ports()).transcribe(FakeSpeechWorld.packets(TWENTY_MIN_PACKETS)).toList()

            val frames = world.streams.sumOf { it.pcm.size }
            assertEquals(TWENTY_MIN_PACKETS * FRAMES, frames, "every PCM frame reached a stream")
            assertTrue(world.renewals.size >= TWENTY_MIN_MS / METERED_CAP_MS, "renewals=${world.renewals.size}")
            world.streams.forEach { s ->
                assertTrue(s.lastAudioAt - s.openedAt < s.key.capMs, "a stream got audio past its key's cap")
            }
        }

    @Test
    fun `a stream the provider closes early is resumed on a new key and the held audio is handed over`() =
        runTest {
            val world = FakeSpeechWorld({ currentTime }).apply { closeFirstAt = EARLY_CLOSE_FRAMES }
            RenewingSpeech(world.ports()).transcribe(FakeSpeechWorld.packets(PACKETS_ONE_MIN)).toList()

            val first = world.streams.first()
            assertEquals(EARLY_CLOSE_FRAMES, first.pcm.size)
            assertEquals(PACKETS_ONE_MIN * FRAMES, world.streams.sumOf { it.pcm.size }, "no PCM frame was lost")
            assertTrue(world.streams.size >= 2)
        }

    @Test
    fun `a refused renewal fails the turn with the speech error`() =
        runTest {
            val world = FakeSpeechWorld({ currentTime }).apply { refuseAfter = 1 }
            val failure =
                runCatching {
                    RenewingSpeech(world.ports()).transcribe(FakeSpeechWorld.packets(PACKETS_ONE_MIN)).toList()
                }.exceptionOrNull()
            assertEquals(NativeAiFailure.SPEECH, (failure as? NativeAiException)?.failure, "failure=$failure")
        }

    @Test
    fun `a refused upgrade fails the turn with the speech error and asks no new key`() =
        runTest {
            listOf(300, 301, 302, 307, 308, 400, 401, 403, 404, 429, 499, 500, 502, 503, 599).forEach { code ->
                val world = FakeSpeechWorld({ currentTime })
                val lines = mutableListOf<String>()
                val refusing =
                    SpeechStreams { key, start, events ->
                        world.opener.open(key, start, events).also { events.closed(code) }
                    }
                val env = NativeAiEnv({ currentTime }, { lines += it })
                val ports = SpeechPorts(world.keys, refusing, { FakeLc3Decoder() }, env)
                val failure =
                    runCatching {
                        RenewingSpeech(ports).transcribe(FakeSpeechWorld.packets(PACKETS_SHORT)).toList()
                    }.exceptionOrNull()
                assertEquals(NativeAiFailure.SPEECH, (failure as? NativeAiException)?.failure, "code=$code $failure")
                assertEquals(code, (failure as? NativeAiException)?.httpStatus, "code=$code: the status rides on it")
                assertEquals(listOf(false), world.renewals, "code=$code: one key, no new key asked")
                assertTrue("speech: stt_close code=$code failure=speech" in lines, "code=$code $lines")
                assertFalse("speech: revoked" in lines, "code=$code: a provider refusal is not a revocation")
            }
        }

    @Test
    fun `a ten minute spoken turn in the native AI window is asked whole, with no EXIT before the answer`() =
        runTest {
            val world = FakeSpeechWorld({ currentTime }).apply { endAtTotal = TEN_MIN_PACKETS * FRAMES }
            val sent = mutableListOf<ByteArray>()
            var asked: String? = null
            val ports =
                NativeAiPorts(
                    {
                        sent += it
                        true
                    },
                    { FakeSpeechWorld.packets(Int.MAX_VALUE) },
                    RenewingSpeech(world.ports()),
                    { q ->
                        asked = q
                        "ok"
                    },
                )
            val session = NativeAiSession(ports, NativeAiEnv({ currentTime }), backgroundScope)
            session.onEvent(NativeAiEvent.WakeUp(NativeAiRig.MAGIC))
            runCurrent()
            assertTrue(sent.isNotEmpty(), "ENTER left at once on WAKE_UP")
            advanceTimeBy(TEN_MIN_MS + TAIL_MS)
            runCurrent()

            val words = asked ?: error("the turn was cut or never asked")
            assertTrue(words.split(" ").count { it == "w" } >= TEN_MIN_MS / WORD_MS - 1, "the whole turn was asked")
            assertTrue(world.renewals.size >= TEN_MIN_MS / CAP_MS)
            session.stop()
        }

    private fun portsWith(
        world: FakeSpeechWorld,
        filter: FillerFilter?,
        trace: (String) -> Unit = {},
        clock: () -> Long,
    ) = SpeechPorts(world.keys, saying(world.opener), { FakeLc3Decoder() }, NativeAiEnv(clock, trace)).also {
        it.fillers = { filter }
    }

    /** The world's streams, but each "word" they send carries a filler (` uh, w`). */
    private fun saying(real: SpeechStreams) =
        SpeechStreams { key, start, events ->
            real.open(
                key,
                start,
                object : SpeechStreamEvents {
                    override fun frame(text: String) =
                        events.frame(if (text == FakeSpeechStream.WORD_FRAME) FILLER_WORD else text)

                    override fun closed(code: Int) = events.closed(code)
                },
            )
        }

    @Test
    fun `fillers he says never reach the turn when the filter is given, and come as said without it`() =
        runTest {
            val filtered = FakeSpeechWorld({ currentTime })
            val clean = RenewingSpeech(portsWith(filtered, FillerTables.filterFor(listOf("en"))) { currentTime })
            val cleanText = clean.transcribe(FakeSpeechWorld.packets(PACKETS_SHORT)).toList().lastWords()
            assertEquals(filtered.wordsSent(), cleanText.split(" ").count { it == "w" }, cleanText)
            assertFalse(cleanText.contains("uh"), cleanText)

            val plainWorld = FakeSpeechWorld({ currentTime })
            val plain = RenewingSpeech(portsWith(plainWorld, null) { currentTime })
            val plainText = plain.transcribe(FakeSpeechWorld.packets(PACKETS_SHORT)).toList().lastWords()
            assertTrue(plainText.startsWith("uh, w uh, w"), plainText)
            assertEquals(plainWorld.wordsSent(), plainText.split(" ").count { it == "uh," }, plainText)
        }

    @Test
    fun `the turn's end logs how many fillers it took out, a count and never a word, and nothing without a filter`() =
        runTest {
            val lines = mutableListOf<String>()
            val world = FakeSpeechWorld({ currentTime })
            val filter = FillerTables.filterFor(listOf("ru", "uk", "en", "fr"))
            RenewingSpeech(portsWith(world, filter, { lines += it }) { currentTime })
                .transcribe(FakeSpeechWorld.packets(PACKETS_SHORT))
                .toList()
            assertEquals(listOf("voice: fillers removed=${world.wordsSent()}"), lines.filter { "fillers" in it })

            val plain = mutableListOf<String>()
            RenewingSpeech(portsWith(FakeSpeechWorld({ currentTime }), null, { plain += it }) { currentTime })
                .transcribe(FakeSpeechWorld.packets(PACKETS_SHORT))
                .toList()
            assertFalse(plain.any { "fillers" in it }, plain.toString())
        }

    private fun List<SttEvent>.lastWords(): String = filterIsInstance<SttEvent.Words>().last().text

    private companion object {
        private const val FILLER_WORD = """{"tokens":[{"text":" uh, w","is_final":true}]}"""
        private const val PACKETS_SHORT = 100
        const val FRAMES = 5
        const val TEN_MIN_MS = 600_000L
        const val TEN_MIN_PACKETS = 6_000
        const val PACKETS_ONE_MIN = 600
        const val CAP_MS = 45_000L
        const val METERED_CAP_MS = 60_000L // the server's key when the operator set a daily limit (T1.452)
        const val TWENTY_MIN_MS = 1_200_000L
        const val TWENTY_MIN_PACKETS = 12_000
        const val EARLY_CLOSE_FRAMES = 700
        const val TAIL_MS = 20_000L
        const val WORD_MS = 1_000L // one word per 50 PCM frames of 10 ms
    }
}
