// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.Executor

/** [G2GlassesText] over a fake driver: SAT-PL-G7 (a) order and (d) text and release, and the state it reports. */
class G2GlassesTextTest {
    private var driver: FakeTextDriver? = null

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun adapter(executor: Executor = TestHooks.direct) =
        G2GlassesText(TestHooks.context, executor, TestHooks.links()) { FakeTextDriver().also { driver = it } }

    private fun fake(): FakeTextDriver = checkNotNull(driver)

    private fun ready() = checkNotNull(DriverHooks.listener).authDone()

    private fun frame(command: Int) = byteArrayOf(0x08, command.toByte())

    @Test
    fun `G7 a - the frame gate and the veto are in place before the driver object exists`() {
        DriverHooks.linkClosed = false
        adapter()
        val atBuild = fake()
        assertTrue(atBuild.linkClosedAtBuild, "the veto must be up when the driver is built")
        assertTrue(atBuild.gateAtBuild.allow(0x80, frame(4)), "the gate must already be the guard (auth row)")
        assertTrue(atBuild.gateAtBuild.allow(0x80, frame(14)), "the base heartbeat row")
        assertFalse(atBuild.gateAtBuild.allow(0xE0, frame(5)), "T1.451: no page frame before a page of ours")
        assertFalse(atBuild.gateAtBuild.allow(0x09, frame(1)), "settings are denied by the guard, not by the default")
        assertFalse(atBuild.gateAtBuild.allow(0x01, frame(1)), "dashboard")
    }

    @Test
    fun `G7 d - showText hands the text to the driver unchanged`() {
        val glasses = adapter()
        glasses.connect()
        ready()
        val texts = listOf("hello", "Zeile 1\nZeile 2\t\u00e4\u00f6\u00fc \u20ac", "  padded  ", "x".repeat(3000), "")
        texts.forEach { glasses.showText(it) }
        assertEquals(texts.map { "sendTextWall:$it" }, fake().names().filter { it.startsWith("sendTextWall") })
    }

    @Test
    fun `G7 d - release raises the veto before sendShutdown, then disconnects`() {
        val glasses = adapter()
        glasses.connect()
        ready()
        assertFalse(DriverHooks.linkClosed, "connect lowered the veto")
        glasses.release()
        assertEquals(listOf("connectBonded", "sendShutdown", "disconnect"), fake().names())
        assertTrue(fake().events.single { it.name == "sendShutdown" }.linkClosed, "the veto was up at sendShutdown")
        assertTrue(DriverHooks.linkClosed)
        assertEquals(GlassesTextState.RELEASED, glasses.state.value)
    }

    @Test
    fun `showText and clear reach the driver only while connected`() {
        val glasses = adapter()
        glasses.showText("before connect")
        glasses.clear()
        glasses.connect()
        glasses.showText("while connecting")
        ready()
        glasses.showText("shown")
        glasses.clear()
        glasses.release()
        glasses.showText("after release")
        glasses.clear()
        assertEquals(listOf("connectBonded", "sendTextWall:shown", "clearDisplay"), fake().names().take(3))
        assertEquals(listOf("sendShutdown", "disconnect"), fake().names().drop(3))
    }

    @Test
    fun `the state follows connect, ready, link loss and release`() {
        val glasses = adapter()
        assertEquals(GlassesTextState.DISCONNECTED, glasses.state.value)
        glasses.connect()
        assertEquals(GlassesTextState.CONNECTING, glasses.state.value)
        ready()
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value)
        checkNotNull(DriverHooks.listener).log("G2: Disconnected LEFT")
        assertEquals(GlassesTextState.DISCONNECTED, glasses.state.value)
        glasses.release()
        checkNotNull(DriverHooks.listener).authDone()
        assertEquals(GlassesTextState.RELEASED, glasses.state.value, "a late driver line does not undo the release")
    }

    @Test
    fun `no bonded pair, a missing permission and a connect stop are error states, the stop also stops the scan`() {
        val noPair = adapter()
        fake().bonded = false
        noPair.connect()
        assertEquals(GlassesTextState.ERROR, noPair.state.value)
        val denied = adapter()
        denied.connect()
        checkNotNull(DriverHooks.listener).permissionMissing()
        assertEquals(GlassesTextState.ERROR, denied.state.value)
        val stopped = adapter()
        stopped.connect()
        checkNotNull(DriverHooks.listener).connectStopped()
        assertEquals(GlassesTextState.ERROR, stopped.state.value)
        assertTrue("stopScan" in fake().names())
    }

    @Test
    fun `a driver line other than the two markers changes nothing`() {
        val glasses = adapter()
        glasses.connect()
        checkNotNull(DriverHooks.listener).log("G2: Connected to LEFT")
        checkNotNull(DriverHooks.listener).log("anything else")
        assertEquals(GlassesTextState.CONNECTING, glasses.state.value)
    }
}
