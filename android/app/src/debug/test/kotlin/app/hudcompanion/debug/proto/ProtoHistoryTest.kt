// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.conversation.ConversationEntry
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

/** T1.349: the Prototype screen's in-memory conversation list (no count limit, oldest first, cleared on `Revoked`). */
class ProtoHistoryTest {
    private val rig = ProtoRig()
    private val entries: List<ConversationEntry> get() = rig.controller.ui.value.entries

    @AfterEach
    fun close() = rig.close()

    private fun up() {
        rig.controller.open()
        rig.await("link started") { rig.link.startThreads.isNotEmpty() }
        rig.linkUp()
        rig.await("ui sees the link") { rig.controller.ui.value.link.connected }
    }

    private fun connectGlasses() {
        rig.controller.connectGlasses()
        rig.await("adapter built") { rig.adapters.isNotEmpty() }
        rig.fake.setState(GlassesTextState.CONNECTED)
    }

    private fun exchange(
        question: String,
        answer: String,
    ) {
        assertTrue(rig.controller.send(question))
        rig.link.answer(answer)
        rig.await("answer listed") { entries.lastOrNull() == ConversationEntry(answer, false) }
    }

    @Test
    fun `60 entries are all kept in order, no count limit applies`() {
        up()
        val all = (1..30).flatMap { i -> listOf(ConversationEntry("q$i", true), ConversationEntry("a$i", false)) }
        (1..30).forEach { exchange("q$it", "a$it") }
        assertEquals(60, all.size)
        assertEquals(all, entries)
        assertEquals("q1", entries.first().text)
        assertEquals(ConversationEntry("a30", false), entries.last())
    }

    @Test
    fun `a question is listed when it is sent, a refused send adds nothing, the answer follows`() {
        rig.controller.open()
        assertFalse(rig.controller.send("link is down"))
        assertEquals(emptyList<ConversationEntry>(), entries)
        up()
        assertTrue(rig.controller.send("first"))
        assertEquals(listOf(ConversationEntry("first", true)), entries)
        rig.link.answer("reply <b>x</b> https://example.org")
        rig.await("answer listed") { entries.size == 2 }
        assertEquals(ConversationEntry("reply <b>x</b> https://example.org", false), entries.last())
    }

    @Test
    fun `A8 Revoked clears the list and a late answer does not refill it`() {
        up()
        connectGlasses()
        exchange("question", "answer")
        assertEquals(2, entries.size)
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.ui.value.revoked }
        assertEquals(emptyList<ConversationEntry>(), entries)
        rig.link.answer("late")
        rig.settle()
        assertEquals(emptyList<ConversationEntry>(), entries)
    }

    @Test
    fun `the answer is in the list when the same call hands it to the glasses`() {
        up()
        connectGlasses()
        rig.controller.send("question")
        rig.link.answer("the answer")
        rig.await("showText") { rig.shown().isNotEmpty() }
        val atShow = rig.adapters.last().entriesAtShow
        val seen = atShow.single()
        assertEquals(ConversationEntry("the answer", false), seen.last())
    }

    @Test
    fun `no entry text reaches stdout, stderr or the glasses log`() {
        val planted = listOf("planted", "entry", "7f3a").joinToString("-")
        val out = ByteArrayOutputStream()
        val (oldOut, oldErr) = System.out to System.err
        System.setOut(PrintStream(out, true))
        System.setErr(PrintStream(out, true))
        try {
            up()
            connectGlasses()
            exchange("ask $planted", "reply $planted")
            rig.settle()
        } finally {
            System.setOut(oldOut)
            System.setErr(oldErr)
        }
        assertFalse(out.toString().contains(planted), "entry text on stdout or stderr")
        assertEquals(null, ProtoGlassesLog.recent().firstOrNull { planted in it })
    }

    @Test
    fun `the proto and conversation sources log nothing and write no file or preference`() {
        val dirs =
            listOf(
                File("src/debug/kotlin/app/hudcompanion/debug/proto"),
                File("src/main/kotlin/app/hudcompanion/conversation"),
            )
        val forbidden =
            listOf(
                "Log.",
                "println",
                "SharedPreferences",
                "openFileOutput",
                "FileOutputStream",
                "writeText",
            )
        val sources = dirs.flatMap { dir -> dir.listFiles { f -> f.extension == "kt" }.orEmpty().toList() }
        assertEquals(dirs.size, dirs.count { it.isDirectory }, "sources found from ${File(".").absolutePath}")
        assertTrue(sources.isNotEmpty(), "sources found from ${File(".").absolutePath}")
        val hits =
            sources.flatMap { f ->
                val code = f.readLines().filterNot { it.trimStart().startsWith("*") }
                code.filter { line -> forbidden.any { it in line } }.map { "${f.name}: ${it.trim()}" }
            }
        assertEquals(SEALED_WRITER, hits.sorted())
    }

    private companion object {
        /** The one file writer: the per-agent chat's sealed store (only sealed bytes; `ChatStoreSealedTest`). */
        val SEALED_WRITER =
            listOf("ChatStore.kt: FileOutputStream(temp).use {", "ChatStore.kt: import java.io.FileOutputStream")
    }
}
