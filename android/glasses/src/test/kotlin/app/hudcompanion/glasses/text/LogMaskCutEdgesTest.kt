// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.glasses.text.log.LogMask
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/** The line cap of the log masking: its edge, an address at every cut offset and separator, long lines, small stack. */
class LogMaskCutEdgesTest {
    private val bytes = listOf("7B", "5C", "9E", "2F", "4A", "8D")

    private fun onSmallStack(
        stackBytes: Long,
        block: () -> String,
    ): String {
        var out: Result<String>? = null
        val thread = Thread(null, { out = runCatching(block) }, "small-stack", stackBytes)
        thread.start()
        thread.join()
        return checkNotNull(out).getOrThrow()
    }

    @Test
    fun `a line of exactly the cap is kept whole, one more character is cut with the mark`() {
        val whole = "y".repeat(LogMask.MAX_LINE)
        assertEquals(whole, LogMask.mask(whole))
        assertEquals("$whole <cut>", LogMask.mask(whole + "y"))
        assertEquals("", LogMask.mask(""))
    }

    @Test
    fun `an address cut at any offset and written with any separator leaves no byte of it`() {
        for (separator in listOf(":", "-", " ", ",")) {
            val address = bytes.joinToString(separator)
            for (offset in 0..address.length + 2) {
                val line = "x".repeat(LogMask.MAX_LINE - offset) + " " + address + " tail"
                val masked = LogMask.mask(line)
                val case = "sep='$separator' offset=$offset"
                assertTrue(masked.length <= LogMask.MAX_LINE + " <cut>".length, case)
                assertTrue(bytes.none { it in masked }, "$case -> ${masked.takeLast(24)}")
            }
        }
    }

    @Test
    fun `the same cut after a driver label keeps the label and no byte of the payload`() {
        for (separator in listOf("", ":", "-", " ")) {
            val payload = bytes.joinToString(separator).repeat(8)
            for (offset in listOf(0, 1, 2, 3, 5, 8, 17)) {
                val masked = LogMask.mask("G2: res: " + "x".repeat(LogMask.MAX_LINE - 9 - offset) + payload)
                assertTrue(bytes.none { it in masked }, "sep='$separator' offset=$offset -> ${masked.takeLast(24)}")
            }
        }
    }

    private fun survives(
        line: String,
        stackKib: Long,
    ): Boolean = runCatching { onSmallStack(stackKib * KIB) { LogMask.mask(line) } }.isSuccess

    private fun minStackKib(line: String): Long {
        var low = 32L
        var high = 4096L
        while (high - low > 16) {
            val mid = (low + high) / 2
            if (survives(line, mid)) high = mid else low = mid
        }
        return high
    }

    @Test
    fun `a line at the cap made of hex pairs masks within half of a 1 MiB thread stack, the margin is printed`() {
        val threePairs = Regex("[0-9A-F]{2}[:\\- ,]?[0-9A-F]{2}[:\\- ,]?[0-9A-F]{2}")
        for (separator in listOf("", ":", "-", " ", ",")) {
            val line = ("0A" + separator).repeat(LogMask.MAX_LINE).take(LogMask.MAX_LINE)
            val needed = minStackKib(line)
            println("LogMask: a ${line.length}-char hex line, separator '$separator', needs about $needed KiB of stack")
            assertTrue(needed <= HALF_MIB_KIB, "sep='$separator' needs $needed KiB")
            val masked = onSmallStack(HALF_MIB_KIB * KIB) { LogMask.mask(line) }
            assertFalse(threePairs.containsMatchIn(masked), "sep='$separator'")
            val driver = onSmallStack(HALF_MIB_KIB * KIB) { LogMask.mask("G2: res: $line") }
            assertTrue(driver.startsWith("G2: res"), driver.take(20))
            assertFalse(threePairs.containsMatchIn(driver), "driver line, sep='$separator'")
        }
    }

    @Test
    fun `seeded random lines up to 3000 characters never throw, stay capped and keep no whole address`() {
        val alphabet = "0123456789abcdefABCDEF:-, xG2res_LR<>\n"
        val address = Regex("(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}")
        for (seed in 1..2) {
            val random = Random(seed)
            repeat(ROUNDS) { round ->
                val length = random.nextInt(0, 3000)
                val body = String(CharArray(length) { alphabet[random.nextInt(alphabet.length)] })
                val line = (if (round % 3 == 0) "G2: res: " else "") + body
                val masked = onSmallStack(256L * 1024) { LogMask.mask(line) }
                assertTrue(masked.length <= MAX_MASKED, "seed=$seed round=$round")
                assertFalse(address.containsMatchIn(masked), "seed=$seed round=$round -> ${masked.take(60)}")
            }
        }
    }

    private companion object {
        const val ROUNDS = 400
        const val KIB = 1024L
        const val HALF_MIB_KIB = 512L
        const val MAX_MASKED = 1000 + 6 + 8 + 2 // the cap, the cut mark, a driver line's masked mark, slack
    }
}
