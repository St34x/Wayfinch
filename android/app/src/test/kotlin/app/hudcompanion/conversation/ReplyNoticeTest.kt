// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkAgents
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.Executor

/**
 * The reply notification decided by the chat (operator 2026-11-21: a reply that lands in the app chat while the chat
 * page is not in front raises our own notification): which completed answers reach the notice, with what title and
 * text, and which never do. The notice is a recorder; whether the app is in front is a test switch.
 */
class ReplyNoticeTest {
    @TempDir
    lateinit var dir: File

    /** What the platform would say about the app being visible, and every answer the notice was asked to post. */
    private var front = true
    private val posted = mutableListOf<ChatMessage>()

    private val notice =
        object : ReplyNotice {
            override fun inFront(): Boolean = front

            override fun post(message: ChatMessage) {
                posted += message
            }
        }

    private val log by lazy {
        val store = ChatStore(File(dir, "files"), ChatSoftSealer())
        ChatLog(store, { NOW }, Executor { it.run() }, notice).also { it.load() }
    }

    private fun titlesAndTexts(): List<Pair<String?, String>> = posted.map { it.agent to it.text }

    @Test
    fun `the chat of the reply's agent on screen with the app in front raises no notification`() {
        log.showing(ChatFilter.Agent("work"))
        log.replied(part("work", "the build is green", agent = "work"))
        log.showing(ChatFilter.All)
        log.replied(part("work", "and the tests too", agent = "work"))
        assertEquals(emptyList<ChatMessage>(), posted)
        assertEquals(2, log.view.value.messages.size, "both answers are listed in the chat")
    }

    @Test
    fun `a reply while the chat is not on screen raises one notification with the agent label and the whole text`() {
        log.replied(part("work", "the build is green", agent = "work"))
        assertEquals(listOf<Pair<String?, String>>("work" to "the build is green"), titlesAndTexts())
        assertEquals("work", posted.single().lane)
    }

    @Test
    fun `a reply while the chat tab is attached but the app is in the background raises one notification`() {
        log.showing(ChatFilter.Agent("work"))
        front = false
        log.replied(part("work", "done", agent = "work"))
        assertEquals(listOf<Pair<String?, String>>("work" to "done"), titlesAndTexts())
    }

    @Test
    fun `a reply of another agent than the one on screen raises one notification`() {
        log.showing(ChatFilter.Agent("assistant"))
        log.replied(part("work", "late result", agent = "work"))
        assertEquals(listOf<Pair<String?, String>>("work" to "late result"), titlesAndTexts())
    }

    @Test
    fun `a long answer in delta parts raises nothing while its parts arrive and one notification at the final part`() {
        val pieces = listOf("a".repeat(1500), "b".repeat(1500), "c".repeat(400))
        log.replied(part("work", pieces[0], corr = "q1", final = false, agent = "work"))
        log.replied(part("work", pieces[1], corr = "q1", final = false, agent = "work"))
        assertEquals(emptyList<ChatMessage>(), posted)
        log.replied(part("work", pieces[2], corr = "q1", agent = "work"))
        assertEquals(listOf<Pair<String?, String>>("work" to pieces.joinToString("")), titlesAndTexts())
    }

    @Test
    fun `a hand-off result with no question of his raises one notification titled with the lane's agent`() {
        log.welcomed(LinkAgents(listOf("assistant"), mapOf("assistant" to "default")))
        val result = "the worker finished: report attached"
        log.replied(part("assistant", result))
        assertEquals(listOf<Pair<String?, String>>("default" to result), titlesAndTexts())
    }

    @Test
    fun `a final part replayed after a reconnect raises nothing more`() {
        val once = part("work", "only once", agent = "work")
        log.replied(once)
        log.replied(once)
        assertEquals(1, posted.size)
        assertEquals(1, log.view.value.messages.size)
    }

    @Test
    fun `an agent switched off in the picker raises no notification, a switched-on one does`() {
        log.welcomed(LinkAgents(listOf("assistant", "work"), mapOf("assistant" to "assistant", "work" to "work")))
        log.replied(part("work", "hidden", agent = "work"))
        assertEquals(emptyList<ChatMessage>(), posted, "work is off on a first run: only the home agent is on")
        log.switched("work", true)
        log.replied(part("work", "shown", agent = "work"))
        assertEquals(listOf<Pair<String?, String>>("work" to "shown"), titlesAndTexts())
    }

    @Test
    fun `planted - a notice that ignores the screen would have posted, so the rule is the chat's`() {
        log.showing(ChatFilter.Agent("work"))
        log.replied(part("work", "seen", agent = "work"))
        assertEquals(0, posted.size)
        front = false
        log.replied(part("work", "unseen", agent = "work"))
        assertEquals(listOf("unseen"), posted.map { it.text }, "only the answer nobody looked at is posted")
    }
}
