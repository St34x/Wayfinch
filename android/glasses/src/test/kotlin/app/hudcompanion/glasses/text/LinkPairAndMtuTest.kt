// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.text.link.LinkHint
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Spec B-03 (no bonded pair: halt + "Pair the glasses first") and B-07 (MTU under 247 ends the attempt) end to end. */
class LinkPairAndMtuTest {
    private var driver: FakeTextDriver? = null

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun adapter() =
        G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) { FakeTextDriver().also { driver = it } }

    @Test
    fun `no pin and no bonded pair halts with the pair-first hint and dials nothing`() {
        val glasses = adapter()
        checkNotNull(driver).bonded = false
        glasses.connect()
        assertEquals(GlassesTextState.ERROR, glasses.state.value)
        assertEquals(LinkHint.PAIR_FIRST, glasses.hint.value)
        assertTrue(checkNotNull(driver).names().none { it.startsWith("connect") }, "nothing may be dialled")
    }

    @Test
    fun `a bonded pair connects with no hint`() {
        val glasses = adapter()
        glasses.connect()
        assertEquals(GlassesTextState.CONNECTING, glasses.state.value)
        assertNull(glasses.hint.value)
    }

    @Test
    fun `an MTU under the floor ends the attempt in ERROR and closes the link`() {
        val glasses = adapter()
        glasses.connect()
        val hooks = checkNotNull(DriverHooks.listener)
        hooks.log("G2: Connected to LEFT: x")
        hooks.log("G2: onMtuChanged LEFT mtu=100 status=0")
        assertEquals(GlassesTextState.ERROR, glasses.state.value)
        assertTrue("disconnect" in checkNotNull(driver).names(), checkNotNull(driver).names().toString())
        assertTrue(TestHooks.logLines.any { it.contains("link failed MtuLow") }, TestHooks.logLines.toString())
    }
}
