// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * T1.450: a lost arm does NOT take the driver down: the live arm stays, the driver arms no timer of its own (hunk K4),
 * reconnect policy is the only retry; the veto stays up until that policy's next connect.
 */
class G2GlassesTextDropTest {
    private var driver: FakeTextDriver? = null

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun adapter() =
        G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) { FakeTextDriver().also { driver = it } }

    private fun listener() = checkNotNull(DriverHooks.listener)

    private fun names() = checkNotNull(driver).names()

    @Test
    fun `a drop of the connected link keeps the live arm (no driver disconnect) and a connect starts again`() {
        val glasses = adapter()
        glasses.connect()
        listener().authDone()
        listener().log("G2: Disconnected LEFT")
        assertEquals(GlassesTextState.DISCONNECTED, glasses.state.value)
        assertEquals(listOf("connectBonded"), names())
        assertFalse(DriverHooks.linkClosed, "the veto stays down: the next connect re-opens only the dropped arm")
        glasses.connect()
        assertEquals(GlassesTextState.CONNECTING, glasses.state.value)
        assertEquals(listOf("connectBonded", "connectBonded"), names())
        assertFalse(DriverHooks.linkClosed)
    }

    @Test
    fun `a drop during an attempt ends the attempt as DISCONNECTED and keeps the live arm`() {
        val glasses = adapter()
        glasses.connect()
        listener().log("G2: Disconnected RIGHT")
        assertEquals(GlassesTextState.DISCONNECTED, glasses.state.value)
        assertEquals(listOf("connectBonded"), names())
    }

    @Test
    fun `a disconnected line with no link up disconnects nothing`() {
        val idle = adapter()
        listener().log("G2: Disconnected LEFT")
        assertEquals(GlassesTextState.DISCONNECTED, idle.state.value)
        assertEquals(emptyList<String>(), names())
        val failed = adapter()
        failed.connect()
        listener().connectStopped()
        listener().log("G2: Disconnected LEFT")
        assertEquals(GlassesTextState.ERROR, failed.state.value, "an error is not turned into a plain drop")
        assertEquals(listOf("connectBonded", "stopScan"), names())
        val released = adapter()
        released.connect()
        released.release()
        val before = names()
        listener().log("G2: Disconnected LEFT")
        assertEquals(GlassesTextState.RELEASED, released.state.value)
        assertEquals(before, names())
    }
}
