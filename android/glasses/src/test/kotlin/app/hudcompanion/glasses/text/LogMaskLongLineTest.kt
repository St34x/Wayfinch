// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.glasses.text.log.LogMask
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * An oversized notification is logged by the driver as one `G2: res:` hex line; the masking regexes recurse per
 * byte, so before the cap a 4 KB frame overflowed the stack and the `StackOverflowError` left the BLE callback.
 */
class LogMaskLongLineTest {
    private fun onSmallStack(block: () -> String): String {
        var out: Result<String>? = null
        val thread = Thread(null, { out = runCatching(block) }, "small-stack", SMALL_STACK)
        thread.start()
        thread.join()
        return checkNotNull(out).getOrThrow()
    }

    @Test
    fun `a 100 KB hex line is masked on a 256 KiB stack, the driver line keeps its label only`() {
        val hex = "0A".repeat(HUGE)
        assertEquals("G2: res <cut>", onSmallStack { LogMask.mask("G2: res: $hex") })
        val plain = onSmallStack { LogMask.mask("payload $hex") }
        assertTrue(plain.length <= LogMask.MAX_LINE + " <cut>".length, "${plain.length}")
        assertFalse(Regex("[0-9A-F]{2}[0-9A-F]{2}").containsMatchIn(plain), plain.take(80))
    }

    @Test
    fun `an address that straddles the cut leaves no byte of it`() {
        val line = "x".repeat(LogMask.MAX_LINE - 8) + " AA:BB:CC:DD:EE:FF tail"
        val masked = LogMask.mask(line)
        assertTrue(masked.endsWith("x <cut>"), masked.takeLast(20))
        assertFalse("AA" in masked || "BB" in masked, masked.takeLast(20))
        assertEquals("short <address>", LogMask.mask("short AA:BB:CC:DD:EE:FF"))
    }

    private companion object {
        const val HUGE = 50_000
        const val SMALL_STACK = 256L * 1024
    }
}
