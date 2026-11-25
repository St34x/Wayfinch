// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.stt

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SttAssemblyTest {
    private val assembly = SttAssembly(SonioxStreamParams(model = "m"))

    private fun token(
        text: String,
        final: Boolean,
    ) = """{"text":"$text","is_final":$final}"""

    private fun frame(vararg tokens: String) = """{"tokens":[${tokens.joinToString(",")}],"total_audio_proc_ms":100}"""

    private fun failure(frame: String): SttStreamException =
        assertThrows(SttStreamException::class.java) { assembly.accept(frame) }

    @Test
    fun `final kept, non-final tail replaced`() {
        assertEquals(
            listOf(SttEvent.Words("Привет")),
            assembly.accept(frame(token("При", true), token("вет", false))),
        )
        assertEquals(listOf(SttEvent.Words("При, ми")), assembly.accept(frame(token(", ми", false))))
        assertEquals(
            listOf(SttEvent.Words("Привет, мир")),
            assembly.accept(frame(token("вет", true), token(", мир", false))),
        )
    }

    @Test
    fun `a tail that becomes final gives the same text and no second event`() {
        assembly.accept(frame(token("При", true), token("вет", false)))
        assertEquals(emptyList<SttEvent>(), assembly.accept(frame(token("вет", true))))
        assertEquals(listOf(SttEvent.Words("Привет мир")), assembly.accept(frame(token(" мир", true))))
    }

    @Test
    fun `an end token gives EndOfUtterance and is not in the words`() {
        val events = assembly.accept(frame(token("Привет", true), token("<end>", true)))
        assertEquals(listOf(SttEvent.Words("Привет"), SttEvent.EndOfUtterance), events)
        assertEquals(listOf(SttEvent.EndOfUtterance), assembly.accept(frame(token("<end>", true))))
    }

    @Test
    fun `a second utterance in the same stream shows only its own text`() {
        assembly.accept(frame(token("Который", true), token(" час", true), token("<end>", true)))
        assertEquals(listOf(SttEvent.Words("Какая")), assembly.accept(frame(token("Какая", false))))
        val second = frame(token("Какая", true), token(" погода", true), token("<end>", true), token("и", false))
        assertEquals(
            listOf(SttEvent.Words("Какая погода"), SttEvent.EndOfUtterance, SttEvent.Words("и")),
            assembly.accept(second),
        )
    }

    @Test
    fun `a leading space is trimmed and a frame without text gives no event`() {
        assertEquals(listOf(SttEvent.Words("Hello")), assembly.accept(frame(token(" Hello", false))))
        assertEquals(emptyList<SttEvent>(), assembly.accept("""{"tokens":[],"final_audio_proc_ms":0}"""))
    }

    @Test
    fun `settled holds only the final tokens of the words, fillers out, and follows each new words event`() {
        val filtered = SttAssembly(SonioxStreamParams(model = "m"), FillerTables.filterFor(listOf("en")))
        filtered.accept(frame(token("uh, what", true), token(" ti", false)))
        assertEquals("what", filtered.settled)
        filtered.accept(frame(token(" time", true), token(" is", false)))
        assertEquals("what time", filtered.settled)
        assertEquals("", assembly.settled)
        assembly.accept(frame(token("a", false)))
        assertEquals("", assembly.settled, "a non-final token is not settled")
    }

    @Test
    fun `the finalize marker is not in the words`() {
        assembly.accept(frame(token("Hi", true)))
        assertEquals(emptyList<SttEvent>(), assembly.accept(frame(token("<fin>", true))))
        assertEquals(listOf(SttEvent.Words("Hi there")), assembly.accept(frame(token(" there", false))))
    }

    @Test
    fun `a finished response marks the stream finished`() {
        assertFalse(assembly.finished)
        assembly.accept("""{"tokens":[],"finished":true}""")
        assertTrue(assembly.finished)
    }

    @Test
    fun `an error response is SPEECH, with the provider code and no text in the message`() {
        val error = failure("""{"error_code":401,"error_message":"secret words here"}""")
        assertEquals(SttFailure.SPEECH, error.failure)
        assertEquals(401, error.providerCode)
        assertFalse(error.message.orEmpty().contains("secret"))
        assertFalse(error.toString().contains("secret"))
    }

    @Test
    fun `408 and every 5xx error response is recoverable, every other code and a bad frame is not`() {
        listOf(408, 500, 502, 503, 504, 599).forEach {
            assertTrue(failure("""{"error_code":$it,"error_message":"x"}""").recoverable, "$it")
        }
        listOf(400, 401, 402, 403, 404, 407, 429, 499, 600).forEach {
            assertFalse(failure("""{"error_code":$it,"error_message":"x"}""").recoverable, "$it")
        }
        assertFalse(failure("[").recoverable, "a bad frame has no provider code")
        assertFalse(SttStreamException(SttFailure.SPEECH).recoverable)
    }

    @Test
    fun `a pong frame gives no words and no failure`() {
        assertEquals(emptyList<SttEvent>(), assembly.accept("""{"type":"pong","id":3}"""))
    }

    @Test
    fun `a bad frame is SPEECH and its text never reaches the message`() {
        val frames =
            listOf(
                """{"tokens":[{"text":"secret words" """,
                "secret words",
                """["secret words"]""",
                """{"tokens":"secret words"}""",
                """{"tokens":["secret words"]}""",
                """{"tokens":[{"text":7,"is_final":true}]}""",
                """{"error_code":"secret words"}""",
                "[".repeat(100) + "secret words",
                """{"tokens":[],"pad":"secret words${"x".repeat(SonioxFields.MAX_FRAME_CHARS)}"}""",
            )
        for (bad in frames) {
            val error = failure(bad)
            assertEquals(SttFailure.SPEECH, error.failure, bad.take(40))
            assertFalse(error.toString().contains("secret"), bad.take(40))
        }
    }

    @Test
    fun `words stay as they were after a bad frame was refused`() {
        assembly.accept(frame(token("Hi", true)))
        failure("not json")
        assertEquals(listOf(SttEvent.Words("Hi you")), assembly.accept(frame(token(" you", false))))
    }

    @Test
    fun `close codes map to a failure`() {
        assertNull(SttFailure.forClose(1000))
        assertEquals(SttFailure.REVOKED, SttFailure.forClose(4403))
        assertEquals(SttFailure.SPEECH, SttFailure.forClose(1006))
        assertEquals(SttFailure.SPEECH, SttFailure.forClose(500))
    }

    @Test
    fun `a provider 403 on the upgrade is a speech failure, not a revocation`() {
        assertEquals(SttFailure.SPEECH, SttFailure.forClose(403))
    }

    private fun russian() = SttAssembly(SonioxStreamParams(model = "m"), FillerTables.filterFor(listOf("ru")))

    @Test
    fun `a filler is out of the live tail and out of the finals, split over tokens as it comes`() {
        val ru = russian()
        assertEquals(emptyList<SttEvent>(), ru.accept(frame(token("Э", false))), "a lone filler shows nothing")
        assertEquals(
            listOf(SttEvent.Words("Я")),
            ru.accept(frame(token("Э", true), token("-э", true), token(",", true), token(" я", false))),
        )
        assertEquals(listOf(SttEvent.Words("Я хотел")), ru.accept(frame(token(" я", true), token(" хотел", false))))
        assertEquals(
            listOf(SttEvent.Words("Я хотел узнать")),
            ru.accept(frame(token(" хотел", true), token(" эм", false), token(" узнать", false))),
        )
        assertEquals(
            listOf(SttEvent.Words("Я хотел узнать, что-то")),
            ru.accept(frame(token(" узнать", true), token(", э-э", true), token(", что-то", false))),
        )
    }

    @Test
    fun `a stream with no filter gives the filler words as they were said`() {
        val plain = SttAssembly(SonioxStreamParams(model = "m"))
        val events = plain.accept(frame(token("Э", true), token("-э", true), token(",", true), token(" я", false)))
        assertEquals(listOf(SttEvent.Words("Э-э, я")), events)
    }

    @Test
    fun `an utterance of fillers only gives no words and the next utterance starts clean`() {
        val ru = russian()
        assertEquals(
            listOf(SttEvent.EndOfUtterance),
            ru.accept(frame(token("Эм", true), token("<end>", true))),
        )
        val next = frame(token("Ммм", true), token(",", true), token(" привет", true), token("<end>", true))
        assertEquals(listOf(SttEvent.Words("Привет"), SttEvent.EndOfUtterance), ru.accept(next))
    }

    @Test
    fun `the russian verb to eat and a text with no filler pass the filter unchanged`() {
        val ru = russian()
        val said = frame(token("Я", true), token(" ем", true), token(" яблоко", false))
        assertEquals(listOf(SttEvent.Words("Я ем яблоко")), ru.accept(said))
    }

    @Test
    fun `the removed count covers every ended utterance and the latest text of the running one`() {
        val all = SttAssembly(SonioxStreamParams(model = "m"), FillerTables.filterFor(listOf("ru", "uk", "en", "fr")))
        assertEquals(0, all.removed)
        all.accept(frame(token("Э-э", true), token(", um", true), token(" да", true), token("<end>", true)))
        assertEquals(2, all.removed)
        all.accept(frame(token("Euh", true), token(" oui", false), token(" хм", false)))
        assertEquals(4, all.removed)
        all.accept(frame(token(" oui", true)))
        assertEquals(3, all.removed, "the tail with its filler was replaced by finals without one")
        assertNull(SttAssembly(SonioxStreamParams(model = "m")).removed, "no filter, no count")
    }
}
