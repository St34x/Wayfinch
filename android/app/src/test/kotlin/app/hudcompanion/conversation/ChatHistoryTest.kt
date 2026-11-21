// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.session.LinkSend
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

/** The history setting (off by default), "Clear chat" only from his tap, and no chat text in any print or string. */
class ChatHistoryTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { ChatRig(dir) }

    private fun answerAt(
        time: Long,
        text: String,
    ) {
        rig.now = time
        rig.log.asked(text, "work", ChatOrigin.TYPED, LinkSend.Sent(ulid()))
    }

    @Test
    fun `by default nothing is ever removed, however old`() {
        answerAt(NOW - 400 * DAY, "a year old")
        answerAt(NOW, "today")
        rig.now = NOW + 1000 * DAY
        rig.log.replied(part("work", "much later"))
        assertEquals(HistoryRule.KeepAll, rig.view.settings.history)
        assertEquals(3, rig.restarted().messages.size)
    }

    @Test
    fun `last 7 days removes older messages, and last N messages keeps the newest N`() {
        answerAt(NOW - 8 * DAY, "old")
        answerAt(NOW - 6 * DAY, "recent")
        answerAt(NOW, "now")
        rig.log.update(ChatSettings(history = HistoryRule.LastDays(7)))
        assertEquals(listOf("recent", "now"), rig.messages.map { it.text })
        rig.log.update(ChatSettings(history = HistoryRule.LastMessages(1)))
        assertEquals(listOf("now"), rig.restarted().messages.map { it.text })
    }

    @Test
    fun `a prune never runs over a chat that could not be read`() {
        answerAt(NOW - 30 * DAY, "old")
        rig.log.update(ChatSettings(history = HistoryRule.LastDays(1)))
        answerAt(NOW, "kept")
        File(dir, "files/chat/log.bin").writeBytes(byteArrayOf(0, 1, 2))
        val damaged = File(dir, "files/chat/log.bin").readBytes()
        val again = rig.restarted()
        assertTrue(again.view.earlierUnreadable)
        again.log.replied(part("work", "new"))
        assertTrue(File(dir, "files/chat/unreadable-1.bin").readBytes().contentEquals(damaged))
    }

    @Test
    fun `Clear chat of one agent or of all is gone after a restart, the set-aside copies with all`() {
        rig.log.replied(part("work", "d"))
        rig.log.replied(part("assistant", "f"))
        File(dir, "files/chat/unreadable-1.bin").writeBytes(byteArrayOf(7))
        rig.log.clear("work")
        assertEquals(listOf("f"), rig.restarted().messages.map { it.text })
        assertTrue(File(dir, "files/chat/unreadable-1.bin").exists(), "one agent's clear keeps the set-aside copy")
        rig.log.clear(null)
        assertEquals(emptyList<ChatMessage>(), rig.restarted().messages)
        assertFalse(File(dir, "files/chat/unreadable-1.bin").exists())
    }

    @Test
    fun `no chat text reaches stdout, stderr or any toString of the chat types`() {
        val secret = canary("print")
        val out = ByteArrayOutputStream()
        val (oldOut, oldErr) = System.out to System.err
        System.setOut(PrintStream(out, true))
        System.setErr(PrintStream(out, true))
        val strings =
            try {
                rig.log.asked("ask $secret", "work", ChatOrigin.VOICE, LinkSend.Sent("q1"))
                val reply = part("work", "answer $secret ", corr = "q1", final = false)
                rig.log.replied(reply)
                rig.log.replied(part("work", "end $secret", corr = "q1"))
                val chatPart = ChatPart("p", "q1", "work", "work", secret, true, NOW)
                listOf(rig.view.toString(), rig.messages.toString(), reply.toString(), chatPart.toString())
            } finally {
                System.setOut(oldOut)
                System.setErr(oldErr)
            }
        assertFalse(secret in out.toString(), "chat text on stdout or stderr")
        strings.forEach { assertFalse(secret in it, it) }
        assertTrue(strings.first().startsWith("ChatView("), "positive control")
    }

    private companion object {
        const val DAY = 86_400_000L
    }
}
