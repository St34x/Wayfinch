// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * The driver's posted notification body fuzzed from three seeds of 1000 frames (to EvenHub, and to every service
 * with a reader check): a malformed notification is dropped, never thrown.
 */
class DriverNotifyHostileFramesFuzzTest : DriverNotifyTestBase() {
    @Test
    fun `fuzz seed 17 - 1000 frames to EvenHub, no exception`() {
        assertClean(fuzz(SEED_A, wide = false))
    }

    @Test
    fun `fuzz seed 4242 - 1000 frames to EvenHub, no exception`() {
        assertClean(fuzz(SEED_B, wide = false))
    }

    @Test
    fun `fuzz seed 90210 - 1000 frames to EvenHub, no exception`() {
        assertClean(fuzz(SEED_C, wide = false))
    }

    @Test
    fun `fuzz seeds 17, 4242, 90210 - 1000 frames each to every service, none throws at a reader`() {
        for (seed in listOf(SEED_A, SEED_B, SEED_C)) {
            val tally = fuzz(seed, wide = true)
            val readers = tally.exceptions.keys.filter { "ProtobufReader" in it || "G2ReceiveManager" in it }
            assertEquals(emptyList<String>(), readers, "seed $seed: ${tally.exceptions}")
        }
    }

    private class Tally {
        val exceptions = sortedMapOf<String, Int>()
        var packets = 0
        var shortLast = 0
    }

    private fun assertClean(tally: Tally) {
        assertEquals(emptyMap<String, Int>(), tally.exceptions)
        assertTrue(tally.packets > FRAMES && tally.shortLast > 0, "the fuzz reached the short last packets: $tally")
    }

    private fun fuzz(
        seed: Int,
        wide: Boolean,
    ): Tally {
        val rnd = Random(seed)
        val tally = Tally()
        repeat(FRAMES) { i ->
            val service = if (wide) SERVICES[rnd.nextInt(SERVICES.size)] else Wire.HUB
            for (frame in fuzzFrames(rnd, i, service)) {
                tally.packets++
                if (frame.size >= 8 && (frame[3].toInt() and 0xFF) < 2 && frame[4] == frame[5]) tally.shortLast++
                feedCounting(tally, frame, if (wide && rnd.nextInt(2) == 0) "L" else "R")
            }
        }
        println("fuzz seed=$seed wide=$wide frames=$FRAMES packets=${tally.packets} exceptions=${tally.exceptions}")
        return tally
    }

    @Suppress("TooGenericExceptionCaught") // the point of the fuzz: any throwable is a finding
    private fun feedCounting(
        tally: Tally,
        frame: ByteArray,
        source: String,
    ) {
        try {
            notifier.feed(frame, source)
        } catch (e: Throwable) {
            val top = e.stackTrace.firstOrNull { it.className.startsWith("app.hudcompanion.g2driver") }
            val site = "${top?.className?.substringAfterLast('.')}.${top?.methodName}:${top?.lineNumber}"
            val where = "${e.javaClass.simpleName} at $site"
            tally.exceptions[where] = (tally.exceptions[where] ?: 0) + 1
        }
    }

    /** One fuzz frame: a list of packets (a sequence for the multi-packet kind). */
    private fun fuzzFrames(
        rnd: Random,
        i: Int,
        service: Int,
    ): List<ByteArray> =
        when (i % KINDS) {
            0 -> listOf(rawBytes(rnd))
            1 -> listOf(skew(rnd, Wire.packet(Wire.hub(rnd.nextBytes(rnd.nextInt(0, 40))), service)))
            2 -> listOf(skew(rnd, Wire.packet(mutatedTouch(rnd), service)))
            3 -> listOf(skew(rnd, Wire.packet(rnd.nextBytes(rnd.nextInt(0, MAX_BYTE - 1)), service, sync = 3)))
            4 -> truncatedSequence(rnd, service)
            else -> listOf(Wire.packet(edgeLength(rnd), service))
        }

    private fun rawBytes(rnd: Random): ByteArray =
        rnd.nextBytes(rnd.nextInt(0, 300)).also { if (it.isNotEmpty() && rnd.nextBoolean()) it[0] = 0xAA.toByte() }

    private fun mutatedTouch(rnd: Random): ByteArray {
        val frame = TOUCHES[rnd.nextInt(TOUCHES.size)].copyOf()
        repeat(rnd.nextInt(1, 4)) { frame[rnd.nextInt(frame.size)] = rnd.nextInt(256).toByte() }
        return frame
    }

    /** A message cut into packets, some dropped, shuffled in half of the cases, some cut short. */
    private fun truncatedSequence(
        rnd: Random,
        service: Int,
    ): List<ByteArray> {
        val payload = Wire.hub(rnd.nextBytes(rnd.nextInt(0, 60)))
        val parts = Wire.message(payload, rnd.nextInt(1, 20), service, rnd.nextInt(4))
        val kept = parts.filterIndexed { k, _ -> k == 0 || rnd.nextInt(4) != 0 }
        return (if (rnd.nextBoolean()) kept.shuffled(rnd) else kept).map { part -> cutShort(rnd, part) }
    }

    private fun cutShort(
        rnd: Random,
        part: ByteArray,
    ): ByteArray {
        if (rnd.nextInt(3) != 0) return part
        return part.copyOf(minOf(part.size, rnd.nextInt(8, 10))).also { it[3] = rnd.nextInt(2).toByte() }
    }

    /** An EvenHub payload whose field-13 length, or a nested length inside it, is a varint edge value. */
    private fun edgeLength(rnd: Random): ByteArray {
        val length = EDGE_LENGTHS[rnd.nextInt(EDGE_LENGTHS.size)]
        val tail = rnd.nextBytes(rnd.nextInt(0, 6))
        if (rnd.nextBoolean()) return Wire.hex("08 02 6A $length") + tail
        return Wire.hex("08 02") + Wire.lenField(13, Wire.hex("1A $length") + tail)
    }

    /** Half of the single packets get a random length, packet count or serial byte. */
    private fun skew(
        rnd: Random,
        frame: ByteArray,
    ): ByteArray {
        if (rnd.nextBoolean()) return frame
        frame[3] = (if (rnd.nextBoolean()) rnd.nextInt(0, 3) else rnd.nextInt(256)).toByte()
        frame[4] = rnd.nextInt(1, 4).toByte()
        frame[5] = rnd.nextInt(1, 4).toByte()
        return frame
    }

    private companion object {
        const val FRAMES = 1000
        const val KINDS = 6
        const val SEED_A = 17
        const val SEED_B = 4242
        const val SEED_C = 90210
        val SERVICES = listOf(0x01, 0x03, 0x04, 0x07, 0x08, 0x09, 0x0D, 0x10, 0x80, 0x81, 0xC4, 0xC5, Wire.HUB)
        val TOUCHES =
            listOf(
                Wire.hub(Wire.intField(1, 9) + Wire.intField(2, 2)),
                Wire.hub(Wire.intField(1, 10)),
                Wire.click(),
            )
        val EDGE_LENGTHS =
            listOf(
                "FF FF FF FF 0F",
                "80 80 80 80 08",
                "FF FF FF FF 07",
                "FF FF FF FF FF FF FF FF FF 01",
                "80 80 80 80 10",
                "83 80 80 80 10",
                "FF FF FF FF FF FF FF FF FF FF 01",
                "05",
                "00",
                "7F",
            )
    }
}
