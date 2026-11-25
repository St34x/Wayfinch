// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.core.revoke.PersistedRevokedFlag
import app.hudcompanion.core.revoke.RevocationHook
import app.hudcompanion.core.revoke.RevocationSequence
import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.core.revoke.RevokedFlagStorage
import app.hudcompanion.hermeslink.link.files.ReceivedFiles
import app.hudcompanion.hermeslink.link.session.LinkSend
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.Executor

/**
 * The revocation's crypto-erase of the chat, through the real `RevocationSequence` and [ChatEntry]: in the same run,
 * before any read at a start with the revoked flag set, nothing stored after it, and nothing without it.
 */
class ChatRevocationTest {
    @TempDir
    lateinit var dir: File

    private val stored = arrayOfNulls<String>(1)
    private val flag =
        PersistedRevokedFlag(
            object : RevokedFlagStorage {
                override fun load(): String? = stored[0]

                override fun save(revokedIdentity: String?) {
                    stored[0] = revokedIdentity
                }
            },
        )
    private val sealer = ChatSoftSealer()
    private val files by lazy { File(dir, "files") }

    private fun sequence(): RevocationSequence =
        RevocationSequence(flag) {}.apply { register(RevocationStep.PERSIST_FLAG) { flag.set("b".repeat(64)) } }

    /** A process's chat entry over [files], registering on [sequence]; [registers] false is the planted negative. */
    private fun entry(
        sequence: RevocationSequence,
        registers: Boolean = true,
        received: ReceivedFiles? = null,
    ): ChatEntry {
        val revocation =
            object : ChatEntry.Revocation {
                override fun register(hook: RevocationHook) {
                    if (registers) sequence.register(RevocationStep.WIPE_CONTENT, hook)
                }

                override fun revoked(): Boolean = flag.isSet()
            }
        return ChatEntry(ChatEntry.Ports(files, sealer, revocation, received = received), Executor { it.run() })
    }

    private fun ChatEntry.seed() {
        log.asked("question", "work", ChatOrigin.TYPED, LinkSend.Sent("q1"))
        log.replied(part("work", "answer", corr = "q1"))
    }

    private fun left(): List<String> =
        files
            .walkTopDown()
            .filter { it.isFile }
            .map { it.name }
            .toList()

    private fun messagesOf(log: ChatLog): List<ChatMessage> = log.view.value.messages

    @Test
    fun `a revocation wipes the file, a set-aside copy and the key in the same run and empties the view`() {
        val sequence = sequence()
        val chat = entry(sequence).apply { seed() }
        File(files, "chat/unreadable-1.bin").writeBytes(byteArrayOf(9))
        assertTrue(left().contains("log.bin"))
        val result = sequence.onSignal(true)
        assertEquals(emptyList<Any>(), result?.failures)
        assertEquals(emptyList<String>(), left())
        assertFalse(sealer.hasKey)
        assertEquals(emptyList<ChatMessage>(), messagesOf(chat.log))
    }

    @Test
    fun `a revocation wipes the received files and their part files with the chat in the same run`() {
        val sequence = sequence()
        val received = ReceivedFiles(File(dir, "cache/received"))
        val chat = entry(sequence, received = received).apply { seed() }
        received.dir.mkdirs()
        File(received.dir, "01JD5Z7Q8G1M3T6N7P8R9S0V1W").writeBytes(byteArrayOf(1))
        File(received.dir, "01JD5Z7Q8G1M3T6N7P8R9S0V1X.part").writeBytes(byteArrayOf(2))
        val result = sequence.onSignal(true)
        assertEquals(emptyList<Any>(), result?.failures)
        assertFalse(received.dir.exists())
        assertEquals(emptyList<ChatMessage>(), messagesOf(chat.log))
    }

    @Test
    fun `the wipe-pending flag is on disk before the key is destroyed`() {
        val sequence = sequence()
        entry(sequence).seed()
        var flagged = false
        sealer.atDestroy = { flagged = File(files, "chat/wipe-pending").exists() }
        sequence.onSignal(true)
        assertTrue(flagged)
    }

    @Test
    fun `a crash after the flag leaves nothing readable and the next start finishes the wipe`() {
        entry(sequence()).seed()
        File(files, "chat/wipe-pending").createNewFile() // the process died right after writing the flag
        val next = entry(sequence())
        assertEquals(emptyList<ChatMessage>(), next.log.view.value.messages)
        assertEquals(emptyList<String>(), left())
        assertFalse(sealer.hasKey)
    }

    @Test
    fun `planted negative - without the registration the revocation leaves the chat on disk`() {
        val sequence = sequence()
        entry(sequence, registers = false).seed()
        sequence.onSignal(true)
        assertTrue(left().contains("log.bin"), "the check would not see a skipped wipe")
    }

    @Test
    fun `after the wipe an answer, a voice question or a write in flight stores nothing and makes no key`() {
        val sequence = sequence()
        val chat = entry(sequence).apply { seed() }
        val keys = sealer.keysMade.get()
        sequence.onSignal(true)
        chat.log.replied(part("work", "late answer"))
        chat.log.asked("spoken", null, ChatOrigin.VOICE, LinkSend.Sent("q9"))
        chat.log.update(ChatSettings())
        assertEquals(emptyList<ChatMessage>(), messagesOf(chat.log))
        assertEquals(emptyList<String>(), left())
        assertEquals(keys, sealer.keysMade.get(), "no new key")
        chat.log.reopen() // a new link after a new enrolment
        assertEquals(emptyList<ChatMessage>(), messagesOf(chat.log), "the new identity starts empty")
        chat.log.replied(part("work", "fresh"))
        assertEquals(listOf("fresh"), messagesOf(chat.log).map { it.text })
    }

    @Test
    fun `a revoked flag set at start wipes before any read and registers the hook first`() {
        entry(sequence()).seed()
        flag.set("c".repeat(64))
        val opensBefore = sealer.opens.get()
        val sequence = sequence()
        val next = entry(sequence)
        assertEquals(opensBefore, sealer.opens.get(), "the store was read before the wipe")
        assertEquals(emptyList<String>(), left())
        assertEquals(emptyList<ChatMessage>(), next.log.view.value.messages)
        next.log.reopen()
        next.seed()
        sequence.run()
        assertEquals(emptyList<String>(), left(), "the hook was registered on the sequence")
    }

    @Test
    fun `chatFirst runs the build before the call and not the call when the build throws`() {
        val order = mutableListOf<String>()
        chatFirst({ order += "build" }) { order += "call" }
        runCatching { chatFirst({ error("no store") }) { order += "late call" } }
        assertEquals(listOf("build", "call"), order)
    }
}
