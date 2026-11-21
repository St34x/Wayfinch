// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.text.log.LogMask
import app.hudcompanion.glasses.text.pin.PinStore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Edges of the compact-address mask and of the failed-pin ERROR state. Values are built at run time. */
class GlassesHardeningEdgesTest {
    private val octets = List(6) { (0xC0 + it).toString(16) }
    private val compact = octets.joinToString("").uppercase()

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun adapter(
        pins: PinStore,
        driver: FakeTextDriver = FakeTextDriver(),
    ) = G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links(pins)) { driver }

    private fun authDone() = checkNotNull(DriverHooks.listener).authDone()

    @Test
    fun `a compact address next to punctuation or an underscore is replaced`() {
        for (line in listOf("mac=$compact;", "addr_$compact", "($compact)", "[$compact]", "own: $compact, next")) {
            val masked = LogMask.mask(line)
            assertFalse(compact in masked.uppercase(), "the compact address survived in: $masked")
            assertTrue("<address>" in masked, masked)
        }
    }

    @Test
    fun `a failed pin write ends in RELEASED after release, and the driver is shut down`() {
        val driver = FakeTextDriver()
        val glasses = adapter(MemoryPins().apply { refuses = true }, driver)
        glasses.connect()
        authDone()
        assertEquals(GlassesTextState.ERROR, glasses.state.value)
        glasses.release()
        assertEquals(GlassesTextState.RELEASED, glasses.state.value)
        assertEquals(listOf("connectBonded", "disconnect", "sendShutdown", "disconnect"), driver.names())
    }

    @Test
    fun `the refusal after a failed pin write is that adapter's, a new adapter with a working store connects`() {
        val failing = adapter(MemoryPins().apply { refuses = true })
        failing.connect()
        authDone()
        assertEquals(GlassesTextState.ERROR, failing.state.value)
        val driver = FakeTextDriver()
        val next = adapter(MemoryPins(), driver)
        next.connect()
        authDone()
        assertEquals(GlassesTextState.CONNECTED, next.state.value)
        assertEquals(listOf("connectBonded"), driver.names())
    }
}
