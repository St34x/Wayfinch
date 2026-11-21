// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.glasses.text.log.GlassesLog
import app.hudcompanion.glasses.text.log.LogMask
import app.hudcompanion.glasses.text.log.MaskingLog
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Edges of the log mask around Bluetooth addresses (the colons inside an address must never act as the cut of a
 * driver line) and hex runs. All values are built at run time, so no address is a literal of the test source.
 */
class LogMaskAddressEdgesTest {
    private val octets = List(6) { (0xB0 + it).toString(16) }

    private fun address(
        separator: String = ":",
        upper: Boolean = true,
    ) = octets.joinToString(separator) { if (upper) it.uppercase() else it }

    private fun assertNoOctets(line: String) {
        for (octet in octets) {
            val bare = Regex("(?<![0-9A-Za-z])$octet(?![0-9A-Za-z])", RegexOption.IGNORE_CASE)
            assertFalse(bare.containsMatchIn(line), "octet $octet survived in: $line")
        }
    }

    @Test
    fun `a lower-case, a dash-separated and an upper-case address are all replaced`() {
        for (shape in listOf(address(), address(upper = false), address("-"), address("-", upper = false))) {
            val masked = LogMask.mask("G2: Sent RING_CONNECT_INFO for MAC $shape")
            assertEquals("G2: Sent RING_CONNECT_INFO for MAC <address>", masked)
        }
    }

    @Test
    fun `an address right after the driver prefix is replaced and no first octet is left`() {
        val masked = LogMask.mask("G2: ${address()} connected")
        assertNoOctets(masked)
        assertTrue("<address>" in masked, masked)
    }

    @Test
    fun `an address followed by a colon is replaced whole, the cut falls after it`() {
        val masked = LogMask.mask("G2: connect to ${address()}: timeout after retries")
        assertNoOctets(masked)
        assertFalse("timeout" in masked, "the detail after the second colon stays cut: $masked")
    }

    @Test
    fun `an address inside an exception line of the driver is replaced`() {
        val masked = LogMask.mask("G2: connectByAddress failed: Invalid device address ${address()}")
        assertNoOctets(masked)
        assertEquals("G2: connectByAddress failed: <masked>", masked)
    }

    @Test
    fun `two addresses in one line and an address in one of our own lines are all replaced`() {
        val other = address(upper = false).replace('b', 'c')
        assertNoOctets(LogMask.mask("G2: connectByAddress - left: ${address()}, right: $other"))
        val own = LogMask.mask("glasses: pinned ${address()} and $other")
        assertEquals("glasses: pinned <address> and <address>", own)
        for (line in listOf("addr=${address()},", "[${address()}]", "(${address()})")) {
            assertNoOctets(LogMask.mask(line))
        }
    }

    @Test
    fun `five octets are not an address and a decision line passes unchanged`() {
        val five = octets.take(5).joinToString(":")
        assertEquals("note $five end", LogMask.mask("note $five end"))
        val decisions =
            listOf("ALLOW svc=0xE0 cmd=5 bytes=34", "DENY svc=0xC4 cmd=-1 bytes=0", "DENY svc=0x01 cmd=0 bytes=1")
        for (line in decisions) {
            assertEquals(line, LogMask.mask(line))
        }
    }

    @Test
    fun `a run of eight or more bytes is replaced with each separator the driver prints`() {
        val bytes = List(16) { (0x30 + it * 3).toString(16) }
        for (separator in listOf(" ", ":", ",", "-", "")) {
            val masked = LogMask.mask("G2: Discovered: mfgData[16]: " + bytes.joinToString(separator))
            assertEquals("G2: Discovered: <masked>", masked, "separator '$separator'")
        }
        // outside a driver line only the separators that cannot read as an address chain are fully replaced
        for (separator in listOf(" ", ",", "")) {
            val own = LogMask.mask("own: " + bytes.joinToString(separator))
            assertEquals("own: <hex>", own, "separator '$separator' outside a driver line")
        }
    }

    @Test
    fun `d1 - an address without separators and one separated by spaces are replaced anywhere in a line`() {
        val compact = address("")
        for (shape in listOf(compact, compact.lowercase(), address(" "))) {
            for (line in listOf("G2: Sent RING_CONNECT_INFO for MAC $shape", "own: mac $shape end", "$shape.")) {
                val masked = LogMask.mask(line)
                assertNoOctets(masked)
                assertFalse(compact in masked.uppercase(), "the compact address survived in: $masked")
                assertTrue("<address>" in masked, masked)
            }
        }
    }

    @Test
    fun `d2 - a run of 7, 8 or 16 bytes separated by colons or dashes keeps no byte outside a driver line`() {
        for (count in listOf(7, 8, 16)) {
            val bytes = List(count) { (0xA0 + it).toString(16) }
            for (separator in listOf(":", "-")) {
                val masked = LogMask.mask("own: " + bytes.joinToString(separator))
                assertEquals("own: <hex>", masked, "$count bytes with '$separator'")
            }
        }
    }

    @Test
    fun `d3 - a driver line whose only colons are inside an address is still cut after its label`() {
        val serial = octets.joinToString("").uppercase().reversed()
        val name = "Lens" + octets[1].uppercase()
        val probe = "G2: ${address()} then name $name G2_L_$serial serial ${serial.take(4)}"
        val masked = LogMask.mask(probe)
        assertNoOctets(masked)
        for (secret in listOf(name, serial, serial.take(4))) assertFalse(secret in masked, "$secret in: $masked")
        assertEquals("G2: <address>: <masked>", masked)
    }

    @Test
    fun `masking twice gives the same line`() {
        val lines =
            listOf(
                "G2: Sent RING_CONNECT_INFO for MAC ${address()}",
                "G2: connect to ${address()}: timeout",
                "glasses: serial=ABC${octets[0]}XYZ",
                "ALLOW svc=0xE0 cmd=5 bytes=34",
            )
        for (line in lines) assertEquals(LogMask.mask(line), LogMask.mask(LogMask.mask(line)), line)
    }

    @Test
    fun `the port gets the masked line, a throwing port loses it, a VM error goes on`() {
        val seen = mutableListOf<String>()
        MaskingLog(GlassesLog { seen += it }).line("G2: Sent RING_CONNECT_INFO for MAC ${address()}")
        assertEquals(listOf("G2: Sent RING_CONNECT_INFO for MAC <address>"), seen)
        MaskingLog(GlassesLog { error("port closed") }).line("G2: anything")
        assertThrows(OutOfMemoryError::class.java) { MaskingLog(GlassesLog { throw OutOfMemoryError() }).line("x") }
    }
}
