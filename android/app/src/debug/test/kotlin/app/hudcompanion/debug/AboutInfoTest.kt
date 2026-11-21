// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AboutInfoTest {
    private val pin = "647f282d12d7decc11f1abeb50baf90cdbdf7ce5ae2fad097b8d10fd41e857d5"

    @Test
    fun `sha256 of abc is the published test vector, for bytes and for a file`(
        @TempDir dir: File,
    ) {
        val abc = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(abc, sha256Hex("abc".toByteArray()))
        val file = File(dir, "a.bin").apply { writeText("abc") }
        assertEquals(abc, sha256Hex(file))
    }

    @Test
    fun `the sha256 of a file larger than the copy buffer matches the bytes`(
        @TempDir dir: File,
    ) {
        val bytes = ByteArray(300_000) { (it % 251).toByte() }
        val file = File(dir, "big.bin").apply { writeBytes(bytes) }
        assertEquals(sha256Hex(bytes), sha256Hex(file))
    }

    @Test
    fun `the commit is the hash part of 0-0-n-hash and a question mark otherwise`() {
        assertEquals("abcdef12", commitOf("0.0.1775-abcdef12"))
        assertEquals("?", commitOf("0.0.0"))
        assertEquals("?", commitOf("0.1"))
        assertEquals("?", commitOf("0.0.5-ABCDEF12"))
        assertEquals("?", commitOf("0.0.5-abc"))
    }

    @Test
    fun `the pin status is same for exactly one equal signer, else different, unset without a pin`() {
        assertEquals(PinStatus.SAME, pinStatus(listOf(pin), pin))
        assertEquals(PinStatus.DIFFERENT, pinStatus(listOf(pin.reversed()), pin))
        assertEquals(PinStatus.DIFFERENT, pinStatus(emptyList(), pin))
        assertEquals(PinStatus.DIFFERENT, pinStatus(listOf(pin, pin), pin))
        assertEquals(PinStatus.UNSET, pinStatus(listOf(pin), ""))
    }

    @Test
    fun `a ring line parses only in its exact shape`() {
        assertEquals(LogEvent(5, LogEvent.Kind.LINK_UP, -1), LogEvent.parse("5 LINK_UP -1"))
        assertNull(LogEvent.parse("5 LINK_UP -1 "))
        assertNull(LogEvent.parse("5  LINK_UP 1"))
        assertNull(LogEvent.parse("5 UNKNOWN 1"))
        assertNull(LogEvent.parse("5 link_up 1"))
        assertNull(LogEvent.parse("${"9".repeat(16)} LINK_UP 1"))
        assertNull(LogEvent.parse("5 LINK_UP ${"9".repeat(11)}"))
    }

    @Test
    fun `the ring keeps the last lines only and survives a missing file`(
        @TempDir dir: File,
    ) {
        val ring = LogRing(File(dir, RING_FILE), maxLines = 3)
        assertEquals(emptyList<LogEvent>(), ring.events())
        for (n in 1..5) ring.append(LogEvent(n.toLong(), LogEvent.Kind.LINK_UP, n))
        assertEquals(listOf(3, 4, 5), ring.events().map { it.code })
    }
}
