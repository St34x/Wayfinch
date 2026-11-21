// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The Even AI rows (`0x07`): six commands with their exact sub-message; SKILL and CONFIG pinned DENY. */
class NativeAiRowTest {
    private val guard = FrameGuard()

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun allowed(payload: ByteArray) = guard.decide(0x07, payload).allowed

    /** `{1 command, 2 magic 0x11, field <sub> = inner}`. */
    private fun frame(
        command: Int,
        sub: Int,
        inner: ByteArray,
    ): ByteArray = bytes(0x08, command, 0x10, 0x11, (sub shl 3) or 2, inner.size) + inner

    private val subOf = mapOf(1 to 3, 2 to 4, 3 to 5, 4 to 6, 5 to 7, 7 to 9, 9 to 11)

    /** A valid inner message of each allowed command. */
    private val innerOf =
        mapOf(
            1 to bytes(0x08, 0x02),
            2 to bytes(0x08, 0x02),
            3 to bytes(0x22, 0x01, 0x41, 0x30, 0x01),
            4 to bytes(),
            5 to bytes(0x22, 0x01, 0x41),
            7 to bytes(0x08, 0x01),
            9 to bytes(0x08, 0x05),
        )

    @Test
    fun `the rows are CTRL VAD_INFO ASK ANALYSE REPLY PROMPT HEARTBEAT and the service is no longer denied whole`() {
        assertEquals(setOf(1, 2, 3, 4, 5, 7, 9), FrameGuard.ALLOWED[0x07])
        assertEquals(setOf(6, 10), FrameGuard.DENIED_COMMANDS[0x07])
        assertFalse(0x07 in FrameGuard.DENIED_SERVICES)
        for ((command, inner) in innerOf) {
            assertTrue(allowed(frame(command, subOf.getValue(command), inner)), "cmd=$command")
        }
    }

    @Test
    fun `CONFIG, the Hey Even off and on frames, is denied, as is SKILL, whatever the payload`() {
        val off = bytes(0x08, 0x0A, 0x10, 0x11, 0x6A, 0x02, 0x10, 0x20) // G2.kt setHeyEven(false)
        val on = bytes(0x08, 0x0A, 0x10, 0x11, 0x6A, 0x04, 0x08, 0x01, 0x10, 0x20)
        assertEquals("DENY svc=0x07 cmd=10 bytes=8", guard.decide(0x07, off).line)
        assertFalse(allowed(on))
        val skill = bytes(0x08, 0x06, 0x10, 0x11, 0x42, 0x04, 0x08, 0x01, 0x10, 0x03)
        assertFalse(allowed(skill))
        for (sub in 1..15) {
            for (inner in innerOf.values) {
                assertFalse(allowed(frame(10, sub, inner)), "CONFIG sub=$sub")
                assertFalse(allowed(frame(6, sub, inner)), "SKILL sub=$sub")
            }
        }
    }

    @Test
    fun `a 0x07 command outside the seven is denied with every sub-message shape`() {
        for (command in (0..127) - setOf(1, 2, 3, 4, 5, 7, 9)) {
            for ((like, inner) in innerOf) {
                assertFalse(allowed(frame(command, subOf.getValue(like), inner)), "cmd=$command like $like")
            }
        }
    }

    @Test
    fun `CTRL passes with status 2 and 3 only (never WAKE_UP), PROMPT with types 1 2 3 7 8, both as two bytes`() {
        for (status in 0..20) assertEquals(status in 2..3, allowed(frame(1, 3, bytes(0x08, status))), "status $status")
        val types = setOf(1, 2, 3, 7, 8)
        for (type in 0..20) assertEquals(type in types, allowed(frame(7, 9, bytes(0x08, type))), "type $type")
        assertFalse(allowed(frame(1, 3, bytes())), "CTRL without a status")
        assertFalse(allowed(frame(7, 9, bytes())), "PROMPT without a type")
        assertFalse(allowed(frame(1, 3, bytes(0x08, 0x82, 0x00))), "status 2 as a two-byte varint")
        assertFalse(allowed(frame(7, 9, bytes(0x08, 0x81, 0x00))), "type 1 as a two-byte varint")
    }

    @Test
    fun `a row frame with a wrong sub-field, an extra field or a second sub-message is denied`() {
        assertFalse(allowed(frame(1, 5, bytes(0x08, 0x02))), "CTRL in the ASK field")
        assertFalse(allowed(frame(5, 3, bytes(0x22, 0x01, 0x41))), "REPLY in the CTRL field")
        assertFalse(allowed(frame(1, 3, bytes(0x08, 0x02)) + bytes(0x18, 0x01)), "extra top-level field")
        assertFalse(allowed(frame(1, 3, bytes(0x08, 0x02)) + bytes(0x1A, 0x02, 0x08, 0x03)), "second CTRL")
        assertFalse(allowed(frame(1, 3, bytes(0x08, 0x02, 0x10, 0x01))), "extra inner field")
        assertFalse(allowed(frame(4, 6, bytes(0x08, 0x01))), "ANALYSE with content")
        assertFalse(allowed(frame(9, 11, bytes())), "HEARTBEAT without a count")
        assertFalse(allowed(frame(9, 11, bytes(0x08, 0x01, 0x10, 0x01))), "HEARTBEAT with a second field")
        val ctrlEnter = frame(1, 3, bytes(0x08, 0x02))
        assertFalse(allowed(ctrlEnter + bytes(0x6A, 0x02, 0x10, 0x20)), "CONFIG smuggled in a CTRL")
        assertFalse(allowed(frame(1, 3, bytes(0x08, 0x02)) + bytes(0x42, 0x02, 0x10, 0x03)), "SKILL smuggled in a CTRL")
        assertFalse(allowed(bytes(0x08, 0x01, 0x08, 0x01, 0x10, 0x11, 0x1A, 0x02, 0x08, 0x02)), "field 1 twice")
        assertFalse(allowed(bytes(0x08, 0x01, 0x10, 0xFF)), "truncated magic varint")
        assertFalse(allowed(bytes(0x08, 0x01, 0x1A, 0x02, 0x08, 0x02)), "no magic")
        assertFalse(allowed(bytes(0x08, 0x01, 0x10, 0x11)), "no sub-message")
        assertFalse(allowed(frame(1, 3, bytes(0x08, 0x02)).copyOf(7)), "truncated")
    }

    @Test
    fun `ASK and REPLY text is at most 512 bytes of valid UTF-8 with fTextEnd 0 or 1`() {
        fun text(data: ByteArray): ByteArray {
            val length = if (data.size < 0x80) bytes(data.size) else bytes(data.size and 0x7F or 0x80, data.size shr 7)
            return bytes(0x22) + length + data
        }
        val big = ByteArray(512) { 0x61 }
        for ((command, sub) in listOf(3 to 5, 5 to 7)) {
            assertTrue(allowed(row(command, sub, text(big))), "512 bytes")
            assertFalse(allowed(row(command, sub, text(ByteArray(513) { 0x61 }))), "513 bytes")
            assertFalse(allowed(frame(command, sub, text(bytes(0xD0)))), "cut inside a code point")
            assertFalse(allowed(frame(command, sub, text(bytes(0x80, 0x41)))), "starts with a continuation byte")
            assertFalse(allowed(frame(command, sub, text(bytes(0xC0, 0x80)))), "overlong")
            assertFalse(allowed(frame(command, sub, bytes(0x30, 0x02))), "fTextEnd 2")
            assertFalse(allowed(frame(command, sub, bytes(0x30, 0x01, 0x30, 0x01))), "fTextEnd twice")
            assertTrue(allowed(frame(command, sub, bytes(0x10, 0x00, 0x22, 0x01, 0x41))), "streamEnable 0")
            assertFalse(allowed(frame(command, sub, bytes(0x10, 0x02, 0x22, 0x01, 0x41))), "streamEnable 2")
            assertFalse(allowed(frame(command, sub, bytes(0x22, 0x00))), "empty text")
            assertFalse(allowed(frame(command, sub, bytes(0x22, 0x01, 0x41, 0x22, 0x01, 0x42))), "text twice")
            assertFalse(allowed(frame(command, sub, bytes(0x22, 0x01, 0x41, 0x40, 0x01))), "unknown inner field")
            assertFalse(allowed(frame(command, sub, bytes(0x30, 0x01))), "end marker without text")
        }
    }

    /** Like [frame] with a two-byte length for an inner message of 128 bytes or more. */
    private fun row(
        command: Int,
        sub: Int,
        inner: ByteArray,
    ): ByteArray {
        val length = bytes(inner.size and 0x7F or 0x80, inner.size shr 7)
        return bytes(0x08, command, 0x10, 0x11, (sub shl 3) or 2) + length + inner
    }

    @Test
    fun `every codec builder passes and the gate line never holds the text`() {
        val secret = "Сейчас 21:05. secret-4711"
        val frames =
            listOf(NativeAiFrames.ask(5, secret), NativeAiFrames.replyEnd(5), NativeAiFrames.vadEnd(5)) +
                NativeAiFrames.replyChunks(secret).map { NativeAiFrames.replyChunk(5, it) } +
                listOf(NativeAiFrames.enter(5), NativeAiFrames.analyse(5), NativeAiFrames.heartbeat(5, 3)) +
                NativeAiPrompt.entries.map { NativeAiFrames.prompt(5, it) }
        for (payload in frames) {
            val decision = guard.decide(0x07, payload)
            assertTrue(decision.allowed, decision.line)
            assertFalse(decision.line.contains("4711") || decision.line.contains("Сейчас"), decision.line)
        }
    }

    @Test
    fun `the widened rows take exactly the reference bytes cmdCnt 0, VAD_END and the empty end REPLY`() {
        val text = bytes(0x22, 0x01, 0x41)
        assertTrue(allowed(frame(3, 5, bytes(0x08, 0x00, 0x10, 0x00) + text)), "ASK with cmdCnt 0 and streamEnable 0")
        assertFalse(allowed(frame(3, 5, bytes(0x08, 0x01) + text)), "cmdCnt 1")
        assertFalse(allowed(frame(3, 5, bytes(0x08, 0x00, 0x08, 0x00) + text)), "cmdCnt twice")
        for (value in 0..20) assertEquals(value == 2, allowed(frame(2, 4, bytes(0x08, value))), "VAD_INFO $value")
        assertFalse(allowed(frame(2, 4, bytes())), "VAD_INFO without a value")
        assertFalse(allowed(frame(2, 4, bytes(0x08, 0x02, 0x10, 0x01))), "VAD_INFO with a second field")
        val end = bytes(0x08, 0x00, 0x10, 0x00, 0x22, 0x00, 0x30, 0x01)
        assertTrue(allowed(frame(5, 7, end)), "the end REPLY")
        assertFalse(allowed(frame(5, 7, bytes(0x22, 0x00, 0x30, 0x00))), "an empty REPLY that is not the end")
        assertFalse(allowed(frame(3, 5, bytes(0x22, 0x00, 0x30, 0x01))), "an empty ASK, even with fTextEnd 1")
    }
}
