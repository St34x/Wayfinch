// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.audio.stt.FillerFilter
import app.hudcompanion.audio.stt.FillerTables
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The phone mic's PCM through the one speech engine: renewals, fillers, refusals and the log, with fakes. */
@OptIn(ExperimentalCoroutinesApi::class)
class DictationSpeechTest {
    private fun pcm(frames: Int): Flow<ByteArray> =
        flow {
            repeat(frames) {
                delay(FRAME_MS)
                emit(ByteArray(FRAME_BYTES))
            }
        }

    private fun pcmPorts(
        world: FakeSpeechWorld,
        lines: MutableList<String>,
        clock: () -> Long,
    ) = SpeechPorts(world.keys, world.opener, { null }, NativeAiEnv(clock, { lines += it })).also {
        it.frames = { PcmFrames }
        it.renewLeadMs = LEAD_MS
    }

    @Test
    fun `five minutes of phone speech on 2 s keys renew by followUp and every PCM byte and word arrives in order`() =
        runTest {
            val world = FakeSpeechWorld({ currentTime }, capMs = CAP_MS)
            val lines = mutableListOf<String>()
            val events = RenewingSpeech(pcmPorts(world, lines) { currentTime }).transcribe(pcm(FIVE_MIN)).toList()

            val sent = world.streams.sumOf { s -> s.pcm.sumOf { it.size.toLong() } }
            assertEquals(FIVE_MIN.toLong() * FRAME_BYTES, sent, "every PCM byte reached a stream")
            assertFalse(world.renewals.first(), "the first key is the dictation's own")
            assertTrue(world.renewals.drop(1).all { it }, "every later key is a followUp")
            assertTrue(world.renewals.size >= FIVE_MIN * FRAME_MS / CAP_MS, "renewals=${world.renewals.size}")
            world.streams.forEach { s -> assertTrue(s.lastAudioAt - s.openedAt < s.key.capMs, "audio past a cap") }
            val last = events.filterIsInstance<SttEvent.Words>().last().text
            assertEquals(world.wordsSent(), last.split(" ").count { it == "w" }, "every word of every stream is kept")
            assertTrue(lines.none { "tok-" in it }, "no key in the log")
        }

    @Test
    fun `the filler filter of his languages cleans the words and a change applies from the next dictation`() =
        runTest {
            var filter: FillerFilter? = null
            val world = FakeSpeechWorld({ currentTime })
            val opener =
                SpeechStreams { key, start, events ->
                    world.opener.open(key, start, events)?.also { events.frame(SPOKEN) }
                }
            val heard = mutableListOf<String>()
            repeat(2) { round ->
                val ports =
                    SpeechPorts(world.keys, opener, { null }, NativeAiEnv({ currentTime })).also {
                        it.frames = { PcmFrames }
                        it.fillers = { filter }
                    }
                val events = RenewingSpeech(ports).transcribe(pcm(SHORT)).toList()
                heard += events.filterIsInstance<SttEvent.Words>().first().text
                if (round == 0) filter = FillerTables.filterFor(listOf("ru", "en"))
            }
            assertEquals("ну э-э send it um now", heard[0], "filter off: the words as spoken")
            assertTrue("send it" in heard[1] && "now" in heard[1], heard[1])
            assertTrue(listOf("э-э", "um").none { w -> heard[1].split(" ").contains(w) }, heard[1])
        }

    @Test
    fun `a refused key fails the dictation after one key request and holds no PCM`() =
        runTest {
            val world = FakeSpeechWorld({ currentTime }).also { it.refuseAfter = 0 }
            val lines = mutableListOf<String>()
            val failed =
                runCatching { RenewingSpeech(pcmPorts(world, lines) { currentTime }).transcribe(pcm(SHORT)).toList() }
            assertTrue(failed.exceptionOrNull() is NativeAiException)
            assertEquals(1, world.renewals.size, "exactly one key asked for the tap")
            assertTrue(world.streams.isEmpty(), "no PCM went anywhere")
            assertTrue(lines.any { it.startsWith("speech: end streams=0 frames=0 bytes=0") }, lines.toString())
        }

    @Test
    fun `a refused upgrade mid-dictation ends it and asks no new key`() =
        runTest {
            val world = FakeSpeechWorld({ currentTime })
            val opener =
                SpeechStreams { key, start, events ->
                    world.opener.open(key, start, events)?.also { events.closed(HTTP_FORBIDDEN) }
                }
            val ports =
                SpeechPorts(world.keys, opener, { null }, NativeAiEnv({ currentTime })).also {
                    it.frames = { PcmFrames }
                }
            val failed = runCatching { RenewingSpeech(ports).transcribe(pcm(SHORT)).toList() }
            assertTrue(failed.exceptionOrNull() is NativeAiException)
            assertEquals(1, world.renewals.size)
        }

    @Test
    fun `a 300 to 599 answer of the speech service ends the dictation with the refused line`() =
        runTest {
            for (status in listOf(301, 403, 503)) {
                val rig = DictationRig(backgroundScope) { currentTime }
                rig.dictation.tap()
                advanceTimeBy(FRAME_MS)
                runCurrent()
                rig.speech.say("so far")
                runCurrent()
                rig.speech.fail(httpStatus = status)
                runCurrent()
                assertFalse(rig.dictation.listening, "status $status")
                assertEquals(DictationNotice.REFUSED, rig.dictation.notice, "status $status")
                assertEquals("so far", rig.field.value, "status $status: his words stay")
            }
            val rig = DictationRig(backgroundScope) { currentTime }
            rig.dictation.tap()
            advanceTimeBy(FRAME_MS)
            runCurrent()
            rig.speech.fail()
            runCurrent()
            assertEquals(DictationNotice.UNAVAILABLE, rig.dictation.notice, "no status: the old line")
        }

    private companion object {
        const val FRAME_MS = 10L
        const val FRAME_BYTES = 320
        const val CAP_MS = 2_000L
        const val LEAD_MS = 500L
        const val FIVE_MIN = 30_000
        const val SHORT = 50
        const val HTTP_FORBIDDEN = 403
        const val SPOKEN = """{"tokens":[{"text":"ну э-э send it um now","is_final":true}]}"""
    }
}
