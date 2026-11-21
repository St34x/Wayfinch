// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.glasses.text.log.LogMask
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * T1.460: the inbound `0x07` frames of APK 5158 (log export of 2026-11-15, two "Hey Even" windows, right arm), built
 * at the logged sizes and field shapes. The log names field numbers, wire types and sizes, not bytes: the four bytes
 * inside the WAKE_UP's inner field 3 and the value of the 5-byte varint field 14 are placeholders, and the COMM_RSP
 * inner field is assumed `{1: 9}` (the heartbeat's command). Each decodes to its event and gives exactly the logged
 * line; the COMM_RSP line now shows its inner varint values.
 */
class RealFrames5158Test {
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private val inner3 = bytes(0x1A, 0x08, 0x08, 0x01, 0x1A, 0x04, 0x08, 0x05, 0x10, 0x07) // {1:1, 3:<4 bytes>}
    private val field14 = bytes(0x70, 0x80, 0x80, 0x80, 0x80, 0x01) // varint, 5 bytes

    private val wake1 = bytes(0x08, 0x01) + inner3 + field14
    private val conf1 = bytes(0x08, 0x01, 0x1A, 0x02, 0x08, 0x02)
    private val rsp1 = bytes(0x08, 0xA1, 0x01, 0x62, 0x02, 0x08, 0x09)
    private val exit1 = bytes(0x08, 0x01, 0x10, 0x01, 0x1A, 0x02, 0x08, 0x03) + field14
    private val wake2 = bytes(0x08, 0x01, 0x10, 0x02) + inner3 + field14
    private val conf2 = bytes(0x08, 0x01, 0x10, 0x02, 0x1A, 0x02, 0x08, 0x02)
    private val rsp2 = bytes(0x08, 0xA1, 0x01, 0x10, 0x02, 0x62, 0x02, 0x08, 0x09)
    private val exit2 = bytes(0x08, 0x01, 0x10, 0x03, 0x1A, 0x02, 0x08, 0x03) + field14

    private val ignored = mutableListOf<String>()
    private val decoder = NativeAiDecoder { ignored += it }

    @Test
    fun `the frames of APK 5158 have the logged sizes and decode to WAKE_UP, ENTER and EXIT with their magic`() {
        val all = listOf(wake1, conf1, rsp1, exit1, wake2, conf2, rsp2, exit2)
        assertEquals(listOf(18, 6, 7, 14, 20, 8, 9, 14), all.map { it.size })
        assertEquals(NativeAiEvent.WakeUp(0), decoder.decode(wake1))
        assertEquals(NativeAiEvent.WakeUp(2), decoder.decode(wake2))
        assertEquals(NativeAiEvent.Enter, decoder.decode(conf1))
        assertEquals(NativeAiEvent.Enter, decoder.decode(conf2))
        assertEquals(NativeAiEvent.Exit, decoder.decode(exit1))
        assertEquals(NativeAiEvent.Exit, decoder.decode(exit2))
        assertNull(decoder.decode(rsp1), "COMM_RSP is no session event")
        assertEquals(listOf("nativeai: inbound ignored cmd=161 bytes=7"), ignored)
    }

    @Test
    fun `each frame gives the line the APK 5158 export showed, the COMM_RSP with its inner values`() {
        val head = "nativeai: in arm=R cmd=1"
        val expected =
            listOf(
                wake1 to "$head status=1 magic=0 bytes=18 unknown=14:w0:5 inner_unknown=3:w2:4",
                conf1 to "$head status=2 magic=0 bytes=6",
                exit1 to "$head status=3 magic=1 bytes=14 unknown=14:w0:5",
                wake2 to "$head status=1 magic=2 bytes=20 unknown=14:w0:5 inner_unknown=3:w2:4",
                conf2 to "$head status=2 magic=2 bytes=8",
                exit2 to "$head status=3 magic=3 bytes=14 unknown=14:w0:5",
                rsp1 to "nativeai: in arm=R cmd=161 magic=0 bytes=7 rsp=1:9",
                rsp2 to "nativeai: in arm=R cmd=161 magic=2 bytes=9 rsp=1:9",
            )
        for ((frame, line) in expected) {
            assertEquals(line, NativeAiFrameLine.of("R", frame))
            assertEquals(line, LogMask.mask(line), "the mask leaves the line unchanged")
        }
    }

    @Test
    fun `a COMM_RSP with an error code shows both inner values, a text field only its size`() {
        val error = bytes(0x08, 0xA1, 0x01, 0x10, 0x02, 0x62, 0x04, 0x08, 0x07, 0x10, 0x03)
        assertEquals("nativeai: in arm=L cmd=161 magic=2 bytes=11 rsp=1:7,2:3", NativeAiFrameLine.of("L", error))
        val text = bytes(0x08, 0xA1, 0x01, 0x62, 0x05, 0x08, 0x07, 0x1A, 0x01, 0x41)
        assertEquals("nativeai: in arm=L cmd=161 magic=0 bytes=10 rsp=1:7,3:w2:1", NativeAiFrameLine.of("L", text))
        val broken = bytes(0x08, 0xA1, 0x01, 0x62, 0x01, 0x08)
        assertEquals("nativeai: in arm=L cmd=161 magic=0 bytes=6 rsp=?", NativeAiFrameLine.of("L", broken))
    }
}
