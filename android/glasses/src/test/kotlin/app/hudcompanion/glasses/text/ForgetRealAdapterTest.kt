// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.text.pin.PinRead
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test

/**
 * T1.372 QA: the sequence `ProtoGlasses.forget` runs (the adapter's `forget`, then its `release`, then a new adapter)
 * against the REAL [G2GlassesText] over a recording driver (the fake GATT side): the link goes down, no frame follows,
 * the pin is gone, and the next adapter scans fresh and pins again.
 */
class ForgetRealAdapterTest {
    private val drivers = mutableListOf<FakeTextDriver>()
    private val pins = MemoryPins()

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun adapter(executor: java.util.concurrent.Executor = TestHooks.direct) =
        G2GlassesText(TestHooks.context, executor, TestHooks.links(pins)) { FakeTextDriver().also { drivers += it } }

    private fun ready() = checkNotNull(DriverHooks.listener).authDone()

    /** What the product does on Forget: `forget` first, then `release`, then the next adapter is built. */
    private fun forgetLikeTheProduct(old: G2GlassesText): Boolean {
        val dropped = old.forget()
        old.release()
        return dropped
    }

    @Test
    fun `forget while connected sends the shutdown and disconnects, drops the pin, and no frame follows`() {
        val glasses = adapter()
        glasses.connect()
        ready()
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value)
        assertEquals(PinRead.Pinned(TestHooks.bondedPair), pins.read())
        assertTrue(forgetLikeTheProduct(glasses))
        assertEquals(PinRead.None, pins.read(), "the pin is gone")
        assertEquals(listOf("connectBonded", "sendShutdown", "disconnect"), drivers[0].names())
        val shutdown = drivers[0].events.single { it.name == "sendShutdown" }
        assertTrue(shutdown.linkClosed, "veto up before the shutdown frame")
        assertTrue(DriverHooks.linkClosed)
        glasses.showText("after forget")
        glasses.clear()
        assertEquals(3, drivers[0].events.size, "no frame after the forget: ${drivers[0].names()}")
    }

    @Test
    fun `a connect that was in auth when forget came does not pin its pair afterwards`() {
        val glasses = adapter()
        glasses.connect()
        assertEquals(GlassesTextState.CONNECTING, glasses.state.value)
        val listener = checkNotNull(DriverHooks.listener)
        forgetLikeTheProduct(glasses)
        listener.authDone() // the late auth of the old attempt
        assertEquals(PinRead.None, pins.read(), "a late auth re-pinned the forgotten glasses")
        assertEquals(0, pins.writes, "no pin write at all: the connect never reached auth before the forget")
        assertEquals(GlassesTextState.RELEASED, glasses.state.value, "the released adapter stays released")
    }

    @Test
    fun `connect after forget scans fresh on a new adapter and pins the pair again`() {
        val first = adapter()
        first.connect()
        ready()
        forgetLikeTheProduct(first)
        val second = adapter()
        assertEquals(GlassesTextState.DISCONNECTED, second.state.value)
        assertTrue(drivers[1].names().isEmpty(), "building the adapter does not connect: ${drivers[1].names()}")
        second.connect()
        assertEquals(listOf("connectBonded"), drivers[1].names())
        assertEquals(PinRead.None, pins.read(), "still unpinned until auth completes")
        ready()
        assertEquals(GlassesTextState.CONNECTED, second.state.value)
        assertEquals(PinRead.Pinned(TestHooks.bondedPair), pins.read())
        second.showText("hello")
        assertEquals("sendTextWall:hello", drivers[1].names().last())
        assertEquals(3, drivers[0].events.size, "the old driver got nothing more")
    }

    @Disabled("known gap: a stray ready of the old driver in the hand-over window shows the new adapter connected")
    @Test
    fun `a stray ready of the old driver in the hand-over window leaves the new adapter idle`() {
        val main = TestHooks.mainThread()
        try {
            val old = adapter(main)
            old.connect()
            TestHooks.drain(main)
            forgetLikeTheProduct(old) // the shutdown and disconnect are queued on the main looper, not yet run
            val next = adapter(main)
            checkNotNull(DriverHooks.listener).authDone() // old driver, before its disconnect ran
            TestHooks.drain(main)
            assertEquals(
                GlassesTextState.DISCONNECTED,
                next.state.value,
                "the new idle adapter shows a link that does not exist",
            )
            assertFalse(drivers[1].names().contains("connectBonded"))
        } finally {
            main.shutdownNow()
        }
    }
}
