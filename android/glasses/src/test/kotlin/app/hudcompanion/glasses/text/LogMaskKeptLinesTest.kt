// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.glasses.text.log.LogMask
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/**
 * The driver lines the log masking keeps whole (spec B-75: status codes kept): a fixed label and one value that holds
 * no name, address, serial or text. Planted negatives: any other text on such a line (a token, a key, an address, a
 * hex run, message text) still cuts the line after its label.
 */
class LogMaskKeptLinesTest {
    @Test
    fun `the per-arm auth answer passes whole for each arm and each value`() {
        for (arm in listOf("L", "R")) {
            for (value in listOf("true", "false", "?")) {
                val line = "G2: Authentication response: $arm secAuth=$value"
                assertEquals(line, LogMask.mask(line))
            }
        }
    }

    @Test
    fun `the scan error code passes whole`() {
        assertEquals("G2: Scan failed with error code: 2", LogMask.mask("G2: Scan failed with error code: 2"))
        assertEquals("G2: Scan failed with error code: -1", LogMask.mask("G2: Scan failed with error code: -1"))
    }

    @Test
    fun `the charging flag still passes whole`() {
        assertEquals("G2: Charging: true", LogMask.mask("G2: Charging: true"))
        assertEquals("G2: Charging: false", LogMask.mask("G2: Charging: false"))
    }

    @Test
    fun `a secret after a kept label is still cut after the label`() {
        val auth = "G2: Authentication response: <masked>"
        assertEquals(auth, LogMask.mask("G2: Authentication response: L secAuth=true token=plantedvalue"))
        assertEquals(auth, LogMask.mask("G2: Authentication response: L secAuth=true key=plantedvalue"))
        assertEquals(auth, LogMask.mask("G2: Authentication response: Lplanted secAuth=true"))
        assertEquals(auth, LogMask.mask("G2: Authentication response: L secAuth=planted"))
        val scan = "G2: Scan failed with error code: <masked>"
        assertEquals(scan, LogMask.mask("G2: Scan failed with error code: 2 what is the weather today"))
        assertEquals(scan, LogMask.mask("G2: Scan failed with error code: plantedvalue"))
        assertEquals("G2: Charging: <masked>", LogMask.mask("G2: Charging: true hello from the transcript"))
    }

    @Test
    fun `an address or a long number in the value place is never kept`() {
        val address = LogMask.mask("G2: Authentication response: 7B:5C:9E:2F:4A:8D secAuth=true")
        assertFalse(address.contains("8D"), address)
        val twelveDigits = LogMask.mask("G2: Scan failed with error code: 123456789012")
        assertFalse(twelveDigits.contains("123456789012"), twelveDigits)
    }

    @Test
    fun `a kept line on two lines is not kept`() {
        val masked = LogMask.mask("G2: Authentication response: L secAuth=true\nplantedvalue")
        assertFalse(masked.contains("plantedvalue"), masked)
    }
}
