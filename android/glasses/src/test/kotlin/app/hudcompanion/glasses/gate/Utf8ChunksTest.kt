// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer

/** The REPLY chunker: at most N bytes per chunk, never a cut inside a code point, the bytes in order. */
class Utf8ChunksTest {
    /** Decodes [chunk] strictly: a chunk that starts or ends inside a code point throws. */
    private fun strict(chunk: ByteArray): String =
        Charsets.UTF_8
            .newDecoder()
            .decode(ByteBuffer.wrap(chunk))
            .toString()

    private fun check(
        text: String,
        max: Int = 512,
    ): List<ByteArray> {
        val chunks = Utf8Chunks.split(text, max)
        for ((index, chunk) in chunks.withIndex()) {
            assertTrue(chunk.size in 1..max, "chunk $index: ${chunk.size} bytes")
            if (index < chunks.lastIndex) assertTrue(chunk.size > max - 4, "chunk $index cut early: ${chunk.size}")
        }
        assertEquals(text, chunks.joinToString("") { strict(it) })
        return chunks
    }

    @Test
    fun `ASCII splits at exactly 512 bytes`() {
        assertEquals(listOf(512, 512, 276), check("a".repeat(1300)).map { it.size })
    }

    @Test
    fun `Cyrillic, CJK and emoji never split a code point, whatever the offset`() {
        val alphabets =
            listOf("Привет мир ", "\u4e2d\u6587\u5b57", "\uD83D\uDE00\uD83D\uDC4D", "é€\uD83D\uDE80ж")
        for (alphabet in alphabets) {
            for (offset in 0..3) check("x".repeat(offset) + alphabet.repeat(400))
        }
    }

    @Test
    fun `every small limit and every prefix length keeps code points whole`() {
        val text = "aé€\uD83D\uDE00Ж中".repeat(30)
        for (max in 4..20) {
            for (start in (0..8).filterNot { text[it].isLowSurrogate() }) check(text.substring(start), max)
        }
    }

    @Test
    fun `an empty text gives no chunk and a limit below one code point is refused`() {
        assertEquals(0, Utf8Chunks.split("", 512).size)
        assertThrows(IllegalArgumentException::class.java) { Utf8Chunks.split("x", 3) }
    }
}
