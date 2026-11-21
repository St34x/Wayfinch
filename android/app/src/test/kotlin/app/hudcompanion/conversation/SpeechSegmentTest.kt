// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import app.hudcompanion.audio.stt.SttEvent as SonioxEvent

/** T1.458: the stream's assembly starts each utterance empty, the turn still keeps every utterance in order. */
class SpeechSegmentTest {
    private fun token(
        text: String,
        final: Boolean,
    ) = """{"text":"$text","is_final":$final}"""

    private fun frame(vararg tokens: String) = """{"tokens":[${tokens.joinToString(",")}]}"""

    @Test
    fun `two utterances of one stream make one turn text, each utterance once`() {
        val segment = SpeechSegment(SpeechKey("s", "wss://example.com", "t", 60_000, "m"), 0)
        segment.words = "который час"
        segment.endUtterance()
        segment.words = "в Париже"
        assertEquals("который час в Париже", segment.text())
        segment.endUtterance()
        assertEquals("который час в Париже", segment.text())
        val events = segment.assembly.accept(frame(token("и", true), token("<end>", true), token("ещё", false)))
        assertEquals(
            listOf(
                SonioxEvent.Words("и"),
                SonioxEvent.EndOfUtterance,
                SonioxEvent.Words("ещё"),
            ),
            events,
        )
    }
}
