// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.glasses.gate.CaseInfoDecode
import app.hudcompanion.glasses.text.log.LogMask
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * The `0x81` caseInfo decode, byte-exact. The real frames of the 2026-11-15 export are masked (`hex=<hex>`), so the
 * fixtures are the captured frames of even-g2-protocol (MIT) `tests/test_g2_device_settings.py:61-62` (`RX_CASE`,
 * `RX_CASE_PUSH`), cut the way its `_payload` does (8-byte header, 2-byte CRC). Their payload sizes, 8 and 12 bytes
 * with top-level fields 1,2,3b, are the sizes and fields of the docked frames in that export (18:40:33, 18:40:41).
 */
class CaseInfoTest {
    private fun hex(text: String): ByteArray =
        if (text.isEmpty()) ByteArray(0) else text.split(' ').map { it.toInt(HEX).toByte() }.toByteArray()

    /** The protobuf payload of a captured one-packet frame: drop the 8-byte header and the 2-byte CRC. */
    private fun payload(frame: String): ByteArray {
        val bytes = hex(frame)
        return bytes.copyOfRange(HEADER, HEADER + bytes[LENGTH_AT] - CRC)
    }

    @Test
    fun `the captured reply and push decode byte-exact`() {
        val reply = payload("aa 12 2b 0a 01 01 81 00 08 01 10 46 1a 02 08 46 2b ed")
        assertArrayEquals(hex("08 01 10 46 1a 02 08 46"), reply)
        assertEquals(CaseInfo(caseBattery = 70, charging = false, lidRaw = 0, inCase = false, error = 0), decode(reply))
        val push = payload("aa 12 aa 0e 01 01 81 01 08 01 10 40 1a 06 08 46 18 01 20 01 86 ef")
        assertArrayEquals(hex("08 01 10 40 1a 06 08 46 18 01 20 01"), push)
        assertEquals(CaseInfo(caseBattery = 70, charging = false, lidRaw = 1, inCase = true, error = 0), decode(push))
    }

    @Test
    fun `proto3 leaves soc 0 out, so a docked caseInfo without soc is 0 percent, not no reading`() {
        assertEquals(CaseInfo(0, false, 0, true, 0), decode(hex("08 01 10 41 1a 02 20 01")))
        assertEquals(CaseInfo(0, true, 1, true, 0), decode(hex("08 01 10 46 1a 06 10 01 18 01 20 01")))
        assertEquals(CaseInfo(0, false, 0, true, 0), decode(hex("08 01 10 47 1a 04 08 00 20 01")), "an explicit 0")
        assertEquals(CaseInfo(null, false, 1, false, 0), decode(hex("08 01 10 48 1a 02 18 01")), "not docked: none")
    }

    @Test
    fun `a docking push without a level, a case on USB, an error and an empty caseInfo`() {
        assertEquals(CaseInfo(0, false, 0, true, 0), decode(hex("08 01 10 41 1a 02 20 01")))
        assertEquals(CaseInfo(55, true, 0, true, 0), decode(hex("08 01 10 42 1a 06 08 37 10 01 20 01")))
        assertEquals(CaseInfo(null, false, 0, false, 3), decode(hex("08 01 10 43 1a 02 28 03")))
        assertEquals(CaseInfo(null, false, 0, false, 0), decode(hex("08 01 10 44 1a 00")))
        assertEquals(CaseInfo(null, false, 2, true, 0), decode(hex("08 01 10 45 1a 06 08 65 18 02 20 01")))
    }

    @Test
    fun `any other 0x81 shape is no caseInfo and is left to the driver's own handler`() {
        val others =
            listOf(
                "",
                "08 02 10 46 1a 02 08 46", // another command
                "10 46 1a 02 08 46", // no command
                "08 01 10 46", // no caseInfo
                "08 01 10 46 1a 02 08", // truncated inside field 3
                "08 01 10 46 1a 01 08", // field 3 is not a message
                "08 01 10 46 1a 02 30 01", // field 6 inside caseInfo
                "08 01 10 46 1a 03 0a 01 00", // a length-delimited field inside caseInfo
                "08 01 10 46 1a 02 08 46 20 01", // an extra top-level field 4
                "0a 01 01 10 46 1a 02 08 46", // field 1 length-delimited
                "08 01 1a 02 08 46 1a 02 08 47", // two caseInfo fields
            )
        others.forEach { assertNull(decode(hex(it)), it) }
    }

    @Test
    fun `the case line carries numbers only and passes the log mask unchanged`() {
        val line = CaseInfoDecode.line(CaseInfo(70, false, 1, true, 0))
        assertEquals("glasses: case in_case=1 lid_raw=1 case_battery=70 case_charging=0 error=0", line)
        assertEquals(line, LogMask.mask(line))
        val noLevel = CaseInfoDecode.line(CaseInfo(null, true, 0, true, 0))
        assertEquals("glasses: case in_case=1 lid_raw=0 case_battery=- case_charging=1 error=0", noLevel)
        assertEquals(noLevel, LogMask.mask(noLevel))
    }

    @Test
    fun `the glasses charging line passes the mask, every other driver detail is still cut`() {
        assertEquals("G2: Charging: true", LogMask.mask("G2: Charging: true"))
        assertEquals("G2: Charging: false", LogMask.mask("G2: Charging: false"))
        assertEquals("G2: Charging: <masked>", LogMask.mask("G2: Charging: true AA:BB:CC:DD:EE:FF"))
        assertEquals("G2: Left firmware: <masked>", LogMask.mask("G2: Left firmware: 2.4.0.24"))
        assertEquals("G2: evenHubCtrl response: <masked>", LogMask.mask("G2: evenHubCtrl response: 080110401A060846"))
    }

    private fun decode(payload: ByteArray): CaseInfo? = CaseInfoDecode.of(payload)

    private companion object {
        const val HEX = 16
        const val HEADER = 8
        const val LENGTH_AT = 3
        const val CRC = 2
    }
}
