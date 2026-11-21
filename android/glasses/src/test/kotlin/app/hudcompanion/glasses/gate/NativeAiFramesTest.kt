// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier

/** Golden bytes of every Even AI builder (field layout of catalogue section 1) and the gate passing each frame. */
class NativeAiFramesTest {
    private val guard = FrameGuard()
    private val magic = 0x11

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun hex(payload: ByteArray): String = payload.joinToString(" ") { "%02X".format(it) }

    private fun assertAllowed(
        command: Int,
        payload: ByteArray,
    ) {
        val decision = guard.decide(NativeAiFrames.SERVICE, payload)
        assertTrue(decision.allowed, "${decision.line} ${hex(payload)}")
        assertEquals("ALLOW svc=0x07 cmd=$command bytes=${payload.size}", decision.line)
    }

    @Test
    fun `CTRL ENTER and EXIT are command 1 with field 3 holding the status`() {
        assertArrayEquals(bytes(0x08, 0x01, 0x10, 0x11, 0x1A, 0x02, 0x08, 0x02), NativeAiFrames.enter(magic))
        assertArrayEquals(bytes(0x08, 0x01, 0x10, 0x11, 0x1A, 0x02, 0x08, 0x03), NativeAiFrames.exit(magic))
        assertAllowed(1, NativeAiFrames.enter(magic))
        assertAllowed(1, NativeAiFrames.exit(magic))
    }

    @Test
    fun `ANALYSE is command 4 with an empty field 6`() {
        assertArrayEquals(bytes(0x08, 0x04, 0x10, 0x11, 0x32, 0x00), NativeAiFrames.analyse(magic))
        assertAllowed(4, NativeAiFrames.analyse(magic))
    }

    @Test
    fun `HEARTBEAT is command 9 with field 11 holding the count, a zero count written too`() {
        assertArrayEquals(bytes(0x08, 0x09, 0x10, 0x11, 0x5A, 0x02, 0x08, 0x05), NativeAiFrames.heartbeat(magic, 5))
        assertArrayEquals(bytes(0x08, 0x09, 0x10, 0x11, 0x5A, 0x02, 0x08, 0x00), NativeAiFrames.heartbeat(magic, 0))
        for (count in listOf(0, 1, 127, 128, Int.MAX_VALUE)) assertAllowed(9, NativeAiFrames.heartbeat(magic, count))
    }

    @Test
    fun `PROMPT is command 7 with field 9 holding the type, every type passes the gate`() {
        val prompt = NativeAiFrames.prompt(magic, NativeAiPrompt.AI_SERVER_ERR)
        assertArrayEquals(bytes(0x08, 0x07, 0x10, 0x11, 0x4A, 0x02, 0x08, 0x08), prompt)
        assertEquals(listOf(1, 2, 3, 7, 8), NativeAiPrompt.entries.map { it.id })
        for (type in NativeAiPrompt.entries) assertAllowed(7, NativeAiFrames.prompt(magic, type))
    }

    @Test
    fun `ASK carries cmdCnt 0, streamEnable 0 and the whole text in field 5, no fTextEnd (reference bytes)`() {
        val ask = NativeAiFrames.ask(magic, "Hi")
        val reference = bytes(0x08, 0x03, 0x10, 0x11, 0x2A, 0x08, 0x08, 0x00, 0x10, 0x00, 0x22, 0x02, 0x48, 0x69)
        assertArrayEquals(reference, ask)
        assertThrows(IllegalArgumentException::class.java) { NativeAiFrames.ask(magic, "") }
        assertAllowed(3, ask)
    }

    @Test
    fun `an ASK of a text over 512 bytes carries its last 512 bytes or fewer, cut at a code point`() {
        val text = "Привет " + "я".repeat(300) // 13 + 600 bytes
        val frame = NativeAiFrames.ask(magic, text)
        assertAllowed(3, frame)
        val sub = checkNotNull(ProtoFields.read(frame)).single { it.number == 5 }
        val inner = checkNotNull(ProtoFields.read(checkNotNull(sub.bytes)))
        val shown = checkNotNull(inner.single { it.number == 4 }.bytes)
        assertEquals(512, shown.size)
        assertEquals("я".repeat(256), String(shown, Charsets.UTF_8))
    }

    @Test
    fun `VAD_INFO VAD_END is command 2 with field 4 holding 2`() {
        assertArrayEquals(bytes(0x08, 0x02, 0x10, 0x11, 0x22, 0x02, 0x08, 0x02), NativeAiFrames.vadEnd(magic))
        assertAllowed(2, NativeAiFrames.vadEnd(magic))
    }

    @Test
    fun `REPLY is a chunk with fTextEnd 0 written, then an end frame with empty text and fTextEnd 1`() {
        val chunk = NativeAiFrames.replyChunk(magic, "Hi".toByteArray())
        val inner = bytes(0x08, 0x00, 0x10, 0x00, 0x22, 0x02, 0x48, 0x69, 0x30, 0x00)
        assertArrayEquals(bytes(0x08, 0x05, 0x10, 0x11, 0x3A, 0x0A) + inner, chunk)
        val end = bytes(0x08, 0x05, 0x10, 0x11, 0x3A, 0x08, 0x08, 0x00, 0x10, 0x00, 0x22, 0x00, 0x30, 0x01)
        assertArrayEquals(end, NativeAiFrames.replyEnd(magic))
        assertThrows(IllegalArgumentException::class.java) { NativeAiFrames.replyChunks("") }
        assertAllowed(5, chunk)
        assertAllowed(5, NativeAiFrames.replyEnd(magic))
    }

    @Test
    fun `a negative magic is an int32 varint of 10 bytes and still passes`() {
        val frame = NativeAiFrames.enter(-1)
        val head = bytes(0x08, 0x01, 0x10, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x01)
        assertArrayEquals(head + bytes(0x1A, 0x02, 0x08, 0x02), frame)
        for (m in listOf(0, 1, 300, Int.MAX_VALUE, Int.MIN_VALUE, -1)) assertAllowed(1, NativeAiFrames.enter(m))
    }

    @Test
    fun `a REPLY of 2500 bytes goes in chunks of at most 512 bytes with fTextEnd 0, all allowed`() {
        val text = "Привет, это ответ Hermes \uD83D\uDE00. ".repeat(60)
        val chunks = NativeAiFrames.replyChunks(text)
        assertTrue(text.toByteArray().size > 2500)
        assertEquals(Utf8Chunks.split(text, 512).size, chunks.size)
        val decoded = java.io.ByteArrayOutputStream()
        for ((index, piece) in chunks.withIndex()) {
            val frame = NativeAiFrames.replyChunk(magic, piece)
            assertAllowed(5, frame)
            val sub = checkNotNull(ProtoFields.read(frame)).single { it.number == 7 }
            val inner = checkNotNull(ProtoFields.read(checkNotNull(sub.bytes)))
            val chunk = checkNotNull(inner.single { it.number == 4 }.bytes)
            assertTrue(chunk.size in 509..512 || index == chunks.lastIndex, "chunk $index has ${chunk.size} bytes")
            assertEquals(listOf(0L), inner.filter { it.number == 6 }.map { it.value }, "fTextEnd of $index")
            decoded.write(chunk)
        }
        assertEquals(text, String(decoded.toByteArray(), Charsets.UTF_8))
    }

    @Test
    fun `the codec has no public builder for SKILL or CONFIG and every builder lands on an allowed command`() {
        val names =
            NativeAiFrames::class.java.declaredMethods
                .filter { Modifier.isPublic(it.modifiers) }
                .map { it.name }
                .toSet()
        val builders = setOf("enter", "exit", "vadEnd", "analyse", "heartbeat", "prompt", "ask")
        assertEquals(builders + setOf("replyChunks", "replyChunk", "replyEnd"), names)
        assertEquals(setOf(1, 2, 3, 4, 5, 7, 9), FrameGuard.ALLOWED[NativeAiFrames.SERVICE])
        val denied = setOf(NativeAiCommand.SKILL, NativeAiCommand.CONFIG)
        assertEquals(denied, FrameGuard.DENIED_COMMANDS[NativeAiFrames.SERVICE])
    }
}
