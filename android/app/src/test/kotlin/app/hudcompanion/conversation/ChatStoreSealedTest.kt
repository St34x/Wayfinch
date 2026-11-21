// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.session.LinkSend
import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.Base64

/** The sealed store on disk: no plain byte, its own key, refused places, atomic writes, damaged files set aside. */
class ChatStoreSealedTest {
    @TempDir
    lateinit var dir: File

    /** Every file under the app's data dir in [rig] that holds [text] as UTF-8, UTF-16 or Base64. */
    private fun holding(
        rig: ChatRig,
        text: String,
    ): List<String> {
        val forms =
            listOf(
                text.toByteArray(Charsets.UTF_8),
                text.toByteArray(Charsets.UTF_16LE),
                text.toByteArray(Charsets.UTF_16BE),
                Base64.getEncoder().encode(text.toByteArray(Charsets.UTF_8)),
            )
        return rig.files().filter { f -> forms.any { f.readBytes().holds(it) } }.map { it.name }
    }

    private fun ByteArray.holds(part: ByteArray): Boolean =
        (0..size - part.size).any { at -> part.indices.all { this[at + it] == part[it] } }

    private fun fill(
        rig: ChatRig,
        text: String,
    ) {
        rig.log.asked("ask $text", "work", ChatOrigin.TYPED, LinkSend.Sent("q1"))
        rig.log.replied(part("work", "part one $text ", corr = "q1", final = false))
        rig.log.replied(part("work", "answer $text", corr = "q1"))
    }

    @Test
    fun `no file of the store holds a canary of a question or an answer, and it reads back`() {
        val rig = ChatRig(dir)
        val secret = canary("store")
        fill(rig, secret)
        assertTrue(rig.files().isNotEmpty())
        assertEquals(emptyList<String>(), holding(rig, secret))
        assertEquals(2, rig.restarted().messages.size)
    }

    @Test
    fun `planted negative - a plain-text sealer leaves the canary on disk and the check sees it`() {
        val rig = ChatRig(dir, PlainSealer())
        val secret = canary("plain")
        fill(rig, secret)
        assertEquals(listOf("log.bin"), holding(rig, secret))
    }

    @Test
    fun `the store key has its own alias and the Keystore sealer asks for no lock or user authentication`() {
        assertEquals("chat-v1", CHAT_KEY_ALIAS)
        val others = listOf("todo-v1", "hermeslink-token-staged-key", "hermeslink-trust-staged-key")
        assertTrue(CHAT_KEY_ALIAS !in others)
        val identity = File(androidRoot, "hermeslink/src/main/kotlin/app/hudcompanion/hermeslink/identity")
        val aliases = identity.walk().filter { it.extension == "kt" }.flatMap { ALIAS.findAll(it.readText()) }
        assertTrue(aliases.none { it.groupValues[1] == CHAT_KEY_ALIAS }, "the identity uses the chat alias")
        val sealer = File(identity, "KeystoreSealer.kt").readText()
        assertTrue("setKeySize(KEY_BITS)" in sealer && "BLOCK_MODE_GCM" in sealer, "positive control")
        listOf("setUserAuthenticationRequired", "setUnlockedDeviceRequired").forEach {
            assertFalse(it in sealer, "$it would keep answers out while the phone is locked")
        }
        val entry = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/conversation/ChatEntry.kt").readText()
        assertTrue("KeystoreSealer(CHAT_KEY_ALIAS)" in entry, "the process store is not sealed by the Keystore")
        assertTrue("app.filesDir" in entry && "app.cacheDir" in entry, "filesDir, with the cache dir refused")
    }

    @Test
    fun `a cache, code cache, external or device-protected dir is refused and filesDir is taken`() {
        val refused =
            listOf(
                File(dir, "cache"),
                File(dir, "code_cache"),
                File("/data/user_de/0/app.example/files"),
                File("/storage/emulated/0/Android/data/app.example/files"),
                File("/sdcard/Android/data/app.example/files"),
            )
        refused.forEach { place ->
            assertThrows<IllegalArgumentException>(place.path) { ChatStore(place, PlainSealer()) }
        }
        val cacheRoot = File(dir, "app/cache")
        assertThrows<IllegalArgumentException> { ChatStore(File(cacheRoot, "deep"), PlainSealer(), listOf(cacheRoot)) }
        ChatStore(File(dir, "app/files"), PlainSealer(), listOf(cacheRoot)) // the app's filesDir: taken
    }

    @Test
    fun `a kill between the temp write and the move leaves the previous chat intact`() {
        val rig = ChatRig(dir)
        fill(rig, "before")
        File(dir, "files/chat/log.bin.tmp").writeBytes(byteArrayOf(1, 2, 3)) // a write that never got moved
        val again = rig.restarted()
        assertEquals(2, again.messages.size)
        assertFalse(again.view.earlierUnreadable)
    }

    @Test
    fun `a bad tag, a truncated file or a Keystore error sets the file aside, never overwrites it, marks it once`() {
        listOf("tag", "truncated", "keystore").forEach { damage ->
            val home = File(dir, damage).apply { mkdirs() }
            val sealer = ChatSoftSealer()
            val rig = ChatRig(home, sealer)
            fill(rig, damage)
            val log = File(home, "files/chat/log.bin")
            when (damage) {
                "tag" -> log.writeBytes(log.readBytes().also { it[it.size - 1] = (it.last() + 1).toByte() })
                "truncated" -> log.writeBytes(log.readBytes().copyOf(log.length().toInt() / 2))
                else -> sealer.failOpen = 1
            }
            val damaged = log.readBytes()
            val again = rig.restarted()
            assertTrue(again.view.earlierUnreadable, damage)
            assertEquals(emptyList<ChatMessage>(), again.messages, damage)
            again.log.asked("new", "work", ChatOrigin.TYPED, LinkSend.Sent("q2"))
            val aside = File(home, "files/chat/unreadable-1.bin")
            assertTrue(aside.readBytes().contentEquals(damaged), "$damage: the damaged bytes are kept as they were")
            again.log.unreadableShown()
            assertFalse(again.view.earlierUnreadable, "$damage: the mark shows once")
            assertEquals(listOf("new"), again.restarted().messages.map { it.text }, "$damage: new ones are stored")
        }
    }

    @Test
    fun `a store over 64 KiB with 300 messages loads whole`() {
        val rig = ChatRig(dir)
        repeat(300) { i -> rig.log.replied(part("work", "answer $i " + "w".repeat(400))) }
        assertTrue(File(dir, "files/chat/log.bin").length() > 64 * 1024)
        val again = rig.restarted()
        assertEquals(300, again.messages.size)
        assertNotEquals(again.messages.first().text, again.messages.last().text)
    }

    @Test
    fun `the chat is still there after a restart, with its settings`() {
        val rig = ChatRig(dir)
        fill(rig, "kept")
        rig.log.update(ChatSettings(history = HistoryRule.KeepAll, allWritesTo = Addressee.LAST_PICKED))
        val again = rig.restarted()
        assertEquals(rig.messages, again.messages)
        assertEquals(Addressee.LAST_PICKED, again.view.settings.allWritesTo)
    }

    private companion object {
        val ALIAS = Regex("""KeystoreSealer\("([^"]+)"\)""")
    }
}
