// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkReply
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.MsgOutKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.455: a spoken turn takes only the `msg.out` parts whose `corr` is its own `msg.in` id (B-61, B-65). */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceAgentCorrTest {
    private val traces = mutableListOf<String>()
    private val server =
        object : VoiceServer {
            var next = 0

            override suspend fun key(renewal: Boolean): SpeechKey? = null

            override fun sendSpoken(
                text: String,
                sessionId: String,
                audioMs: Long,
            ): String = "MSGIN${++next}"
        }
    private val agent = VoiceAgent({ server }, { "S1" to 0L }, { traces += it })

    private fun part(
        corr: String?,
        text: String,
        final: Boolean,
    ) = LinkReply(corr, MsgOutBody(MsgOutKind.ANSWER, text, "chat", final))

    @Test
    fun `only the parts with the turn's corr make the answer, others go to the phone list`() =
        runTest {
            val answer = async { agent.answer("question") }
            runCurrent()
            assertEquals(SpokenRoute.LATE, agent.offer(part("OTHER", "foreign words", true), listening = true))
            assertEquals(SpokenRoute.LATE, agent.offer(part(null, "a notice", false), listening = true))
            assertEquals(SpokenRoute.TURN, agent.offer(part("MSGIN1", "one ", false), listening = true))
            assertEquals(SpokenRoute.LATE, agent.offer(part("MSGIN0", "old", true), listening = true))
            assertEquals(SpokenRoute.TURN, agent.offer(part("MSGIN1", "two", true), listening = true))
            runCurrent()
            assertTrue(answer.isCompleted)
            assertEquals("one two", answer.await())
        }

    @Test
    fun `the answer of an earlier spoken turn after the window closed is listed only, never drawn`() =
        runTest {
            val answer = async { agent.answer("question") }
            runCurrent()
            answer.cancel() // the glasses left before the answer came
            runCurrent()
            assertEquals(SpokenRoute.LATE, agent.offer(part("MSGIN1", "late", true), listening = false))
            assertEquals(SpokenRoute.NONE, agent.offer(part("TYPED9", "typed answer", true), listening = false))
            assertEquals(SpokenRoute.NONE, agent.offer(part(null, "notice", true), listening = false))
        }

    @Test
    fun `a reply for another id while listening is traced by ids and sizes only, never its text`() =
        runTest {
            val answer = async { agent.answer("question") }
            runCurrent()
            agent.offer(part("OTHER", "geheime Worte", true), listening = true)
            val line = traces.single { it.startsWith("voice: late answer") }
            assertEquals("voice: late answer corr=OTHER open=MSGIN1 bytes=13", line)
            assertFalse(traces.any { it.contains("geheime") })
            answer.cancel()
        }
}
