// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The charging-case seam: every inbound `0x81` payload reaches the case sink raw, before the probe and the driver's own
 * `0x81` handler (which stays routed as upstream has it); settings field 13 left out next to field 12 reads as "not
 * charging" (hunk C1).
 */
class CaseSeamTest {
    private val seen = mutableListOf<String>()

    private fun caseSink(fail: Boolean = false) =
        DriverHooks.CaseSink { payload ->
            if (fail) error("sink down")
            seen += payload.joinToString(" ") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        }

    @AfterEach
    fun reset() {
        DriverHooks.case = null
        DriverHooks.probe = null
    }

    @Test
    fun `only a 0x81 payload goes to the case sink, raw, also with no probe sink`() {
        DriverHooks.case = caseSink()
        val push = byteArrayOf(0x08, 0x01, 0x10, 0x40, 0x1A, 0x06, 0x08, 0x46, 0x18, 0x01, 0x20, 0x01)
        for (sid in listOf(0x81, 0x80, 0x09, 0x0D, 0xE0, 0x07)) LinkHooks.inbound(sid.toByte(), push, "R")
        assertEquals(listOf("08 01 10 40 1a 06 08 46 18 01 20 01"), seen)
    }

    @Test
    fun `the probe still gets the 0x81 frame and a throwing case sink is survived`() {
        DriverHooks.probe =
            DriverHooks.ProbeSink { sid, data, arm -> seen += "probe ${sid.toString(16)}:$arm:${data.size}" }
        DriverHooks.case = caseSink(fail = true)
        LinkHooks.inbound(0x81.toByte(), byteArrayOf(0x08, 0x01), "R")
        assertEquals(listOf("probe 81:R:2"), seen)
    }

    @Test
    fun `G2 keeps its 0x81 route, and a battery without field 13 is not charging`() {
        val text = File(G2Structure.moduleDir, "src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readText()
        assertTrue("            ServiceID.EVEN_HUB_CTRL.value -> handleEvenHubCtrlResponse(payload)" in text)
        assertTrue("        ((fields[13] as? Int) ?: 0.takeIf { fields[12] is Int })?.let { charging ->" in text)
        assertEquals(0x81, LinkHooks.CASE_SERVICE)
    }
}
