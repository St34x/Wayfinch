// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The mic seam (T1.443): the driver's `DeviceManager.handleGlassesMicData` hands every LC3 packet to the installed
 * `DriverHooks.mic`; with none installed the packet is dropped, and a sink that throws loses only that packet.
 */
class MicSeamTest {
    private val seen = mutableListOf<ByteArray>()

    @AfterEach
    fun reset() {
        DriverHooks.mic = null
    }

    @Test
    fun `Given a sink, When the driver calls handleGlassesMicData, Then the sink gets that array`() {
        DriverHooks.mic = DriverHooks.MicSink { seen += it }
        val packet = ByteArray(200) { it.toByte() }
        DeviceManager.getInstance().handleGlassesMicData(packet, 40)
        assertEquals(1, seen.size)
        assertSame(packet, seen.single())
    }

    @Test
    fun `Given no sink, Then the packet is dropped and nothing is thrown`() {
        DeviceManager.getInstance().handleGlassesMicData(ByteArray(200), 40)
        assertTrue(seen.isEmpty())
    }

    @Test
    fun `Given a sink that throws, Then only that packet is lost, a VM error goes on`() {
        DriverHooks.mic = DriverHooks.MicSink { error("boom") }
        DeviceManager.getInstance().handleGlassesMicData(ByteArray(200), 40)
        DriverHooks.mic = DriverHooks.MicSink { throw OutOfMemoryError() }
        assertThrows(OutOfMemoryError::class.java) {
            DeviceManager.getInstance().handleGlassesMicData(ByteArray(200), 40)
        }
    }

    @Test
    fun `the shim forwards to the hooks and keeps no copy of the audio`() {
        val text = File(G2Structure.moduleDir, "src/main/kotlin/app/hudcompanion/g2driver/DeviceStore.kt").readText()
        val body = text.substringAfter("fun handleGlassesMicData(").substringBefore("fun sendCurrentState")
        assertTrue("DriverHooks.micPacket(" in body, "the shim does not hand the packet to the hooks")
        assertTrue(!Regex("""copy|List<|MutableList|add\(|\+=|File|Log|println""").containsMatchIn(body), body)
    }

    /** A 205-byte mic packet: 200 audio bytes all [fill], the 4 trailer bytes, then the counter (byte 204). */
    private fun packet(
        counter: Int,
        fill: Int = 0x11,
    ): ByteArray = ByteArray(205) { if (it == 204) counter.toByte() else fill.toByte() }

    private val events = mutableListOf<String>()

    private fun counting() {
        DriverHooks.mic =
            object : DriverHooks.MicSink {
                override fun packet(data: ByteArray) = Unit

                override fun duplicate(arm: String) {
                    events += "dup:$arm"
                }

                override fun raw(
                    arm: String,
                    counter: Int,
                ) {
                    events += "raw:$arm:$counter"
                }
            }
    }

    @Test
    fun `a packet is a duplicate only when it repeats the same arm's last counter, every packet is told raw first`() {
        counting()
        val arm = "L" + System.nanoTime() // a fresh arm: the counters are process-wide
        assertTrue(DriverHooks.micFresh(arm, packet(7)))
        assertFalse(DriverHooks.micFresh(arm, packet(7)), "the same counter again on the same arm")
        assertTrue(DriverHooks.micFresh(arm, packet(8)))
        assertEquals(listOf("raw:$arm:7", "raw:$arm:7", "dup:$arm", "raw:$arm:8"), events)
    }

    @Test
    fun `both arms sending the same packet keep both copies (the app's tap picks one arm), nothing is mixed here`() {
        counting()
        val stamp = System.nanoTime()
        val (left, right) = "L$stamp" to "R$stamp"
        assertTrue(DriverHooks.micFresh(left, packet(42)))
        assertTrue(DriverHooks.micFresh(right, packet(42)), "the right copy is not the left arm's duplicate")
        assertEquals(listOf("raw:$left:42", "raw:$right:42"), events)
    }

    @Test
    fun `two packets with equal audio but new counters are both fresh (no content compare)`() {
        counting()
        val arm = "L" + System.nanoTime()
        assertTrue(DriverHooks.micFresh(arm, packet(1, fill = 0)))
        val silent = packet(2, fill = 0)
        assertTrue(DriverHooks.micFresh(arm, silent), "silence repeats byte for byte; its counter does not")
        assertTrue(DriverHooks.micFresh(arm, ByteArray(200)))
        assertTrue(DriverHooks.micFresh(arm, ByteArray(200)), "no trailer: never a duplicate")
        assertEquals(listOf("raw:$arm:1", "raw:$arm:2", "raw:$arm:-1", "raw:$arm:-1"), events)
    }
}
