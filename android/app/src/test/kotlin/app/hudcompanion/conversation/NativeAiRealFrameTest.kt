// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.glasses.gate.NativeAiDecoder
import app.hudcompanion.glasses.gate.NativeAiFrames
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.458, T1.461: the frames his glasses really sent go through the real decoder of `:glasses` into the session on the
 * fake glasses. APK 5153: WAKE_UP 20 bytes and the close 14 bytes, top-level fields `[1, 2, 3, 14]`. APK 5158 (the
 * frames of its log, the unknown bytes are zeros here): WAKE1 18 bytes with NO magic field,
 * the 6-byte ENTER confirm, the COMM_RSP, EXIT1, then WAKE2 with magic 2. ENTER and a heartbeat leave at once with a
 * fresh magic (never the WAKE_UP's), the heartbeat every 2 s; nothing shows an error screen while he says nothing; the
 * close ends the window.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NativeAiRealFrameTest {
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /** 08 01 | 10 2A | 1A 02 08 01 | 72 0A <10 bytes>: 20 bytes. */
    private val wake = bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x02, 0x08, 0x01, 0x72, 0x0A) + ByteArray(10) { 0x53 }

    /** 08 01 | 10 2A | 1A 02 08 03 | 70 80 80 80 80 01: 14 bytes. */
    private val close = bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x02, 0x08, 0x03, 0x70, 0x80, 0x80, 0x80, 0x80, 0x01)

    private val field14 = bytes(0x70, 0x80, 0x80, 0x80, 0x80, 0x01)

    /** WAKE1 18 B = 08 01 | 1A 08 08 01 1A 04 ?? ?? ?? ?? | 70 <5-byte varint> (no field 2: magic 0). */
    private val wake1 = bytes(0x08, 0x01, 0x1A, 0x08, 0x08, 0x01, 0x1A, 0x04, 0, 0, 0, 0) + field14

    /** CONF1 6 B = 08 01 | 1A 02 08 02; RSP1 7 B = 08 A1 01 | 62 02 08 09. */
    private val conf1 = bytes(0x08, 0x01, 0x1A, 0x02, 0x08, 0x02)
    private val rsp1 = bytes(0x08, 0xA1, 0x01, 0x62, 0x02, 0x08, 0x09)

    /** EXIT1 14 B = 08 01 | 10 01 | 1A 02 08 03 | 70 <5-byte varint>. */
    private val exit1 = bytes(0x08, 0x01, 0x10, 0x01, 0x1A, 0x02, 0x08, 0x03) + field14

    /** WAKE2 20 B = 08 01 | 10 02 | 1A 08 08 01 1A 04 ?? ?? ?? ?? | 70 <5-byte varint>. */
    private val wake2 = bytes(0x08, 0x01, 0x10, 0x02, 0x1A, 0x08, 0x08, 0x01, 0x1A, 0x04, 0, 0, 0, 0) + field14

    @Test
    fun `the real 5153 WAKE_UP gives ENTER and a heartbeat at once, a fresh magic each, the close ends it`() =
        runTest {
            assertEquals(20, wake.size)
            assertEquals(14, close.size)
            val rig = NativeAiRig(this)
            val lines = mutableListOf<String>()
            val decoder = NativeAiDecoder { lines += it }
            decoder.decode(wake)?.let(rig.session::onEvent)
            rig.advance(0)
            val enter = rig.frames.first()
            assertEquals(sent(0, NativeAiFrames.enter(1)), enter, "ENTER takes magic 1, not the WAKE_UP's 0x2A")
            rig.advanceTo(6_000)
            val beats = rig.frames.drop(1)
            assertEquals((0..3).map { sent(2_000L * it, NativeAiFrames.heartbeat(2 + it, 1 + it)) }, beats)
            decoder.decode(close)?.let(rig.session::onEvent)
            rig.advance(0)
            assertFalse(rig.session.busy, "the close ends the session")
            val count = rig.frames.size
            rig.advance(10_000)
            assertEquals(count, rig.frames.size, "no frame after the close")
            assertTrue(rig.traces.any { it.startsWith("nativeai: enter sent=true magic=1 ms=0") }, "${rig.traces}")
            assertTrue(rig.traces.any { it.startsWith("nativeai: turn_start wake_magic=42 ") }, "${rig.traces}")
            assertEquals(4, rig.traces.count { it.startsWith("nativeai: ai_hb ") }, "${rig.traces}")
            assertTrue(rig.traces.any { it == "nativeai: turn_end reason=glasses_exit" }, "${rig.traces}")
            assertEquals(emptyList<String>(), lines, "both real frames decode, no ignored line")
            rig.close()
        }

    @Test
    fun `the real 5158 sequence - no error screen while he is silent, both windows close on his EXIT`() =
        runTest {
            assertEquals(listOf(18, 6, 7, 14, 20), listOf(wake1, conf1, rsp1, exit1, wake2).map { it.size })
            val rig = NativeAiRig(this)
            val decoder = NativeAiDecoder { }
            val feed = { frame: ByteArray ->
                decoder.decode(frame)?.let(rig.session::onEvent)
                rig.advance(0)
            }
            feed(wake1)
            assertEquals(listOf(sent(0, NativeAiFrames.enter(1)), sent(0, NativeAiFrames.heartbeat(2, 1))), rig.frames)
            rig.advanceTo(300)
            feed(conf1)
            feed(rsp1)
            rig.advanceTo(10_000)
            assertTrue(rig.frames.none { it.hex.startsWith(PROMPT_HEAD) }, "an error screen at ${rig.frames}")
            val beats = rig.frames.filter { it.hex.startsWith(HEARTBEAT_HEAD) }.map { it.at }
            assertEquals((0L..10_000L step 2_000L).toList(), beats)
            feed(exit1)
            assertFalse(rig.session.busy)
            val first = rig.frames.size
            rig.advanceTo(20_000)
            assertEquals(first, rig.frames.size, "a frame after his EXIT")
            feed(wake2)
            assertTrue(rig.session.busy)
            val second = rig.frames.drop(first)
            assertEquals(shape(20_000, NativeAiFrames.enter(0)), second[0].at to bare(second[0].hex))
            assertTrue(second.none { magicOf(it.hex) == 2 || magicOf(it.hex) == 0 }, "the WAKE2 magic was echoed")
            assertEquals(first + 1, magicOf(second[0].hex), "the magic counter goes on: ${rig.magics}")
            rig.close()
        }

    private companion object {
        private const val PROMPT_HEAD = "0807"
        private const val HEARTBEAT_HEAD = "0809"
    }
}
