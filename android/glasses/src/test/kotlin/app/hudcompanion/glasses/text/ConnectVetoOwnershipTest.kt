// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService

/**
 * The connect veto across adapters (V1, V2) and across threads (V4), through the real `GattConnect` shim. With
 * `isReturnDefaultValues` the unit-test android.jar returns null from `connectGatt` instead of throwing, so "opened a
 * client" = the shim got as far as choosing an overload (`DriverHooks.connectApiUsed` set), never a thrown error.
 */
class ConnectVetoOwnershipTest {
    private val drivers = mutableListOf<FakeTextDriver>()
    private val mains = mutableListOf<ExecutorService>()

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() {
        TestHooks.reset()
        mains.forEach { it.shutdownNow() }
    }

    private fun adapter(executor: Executor = TestHooks.direct): G2GlassesText =
        G2GlassesText(TestHooks.context, executor, TestHooks.links()) { FakeTextDriver().also { drivers += it } }

    private fun ready() = checkNotNull(DriverHooks.listener).authDone()

    @Test
    fun `V1 - a new adapter raises the veto before it builds its driver, and a queued scan result opens nothing`() {
        val first = adapter()
        first.connect()
        ready()
        assertFalse(DriverHooks.linkClosed, "the first adapter is connected")
        adapter()
        val (older, newer) = drivers
        assertTrue(newer.linkClosedAtBuild, "the veto was up when the new driver was built")
        assertTrue(DriverHooks.linkClosed)
        assertFalse(older.scanResult(older.ownCallback()), "a result queued for the older driver opened a client")
        assertFalse(newer.scanResult(newer.ownCallback()), "no connect() yet: nothing may open")
    }

    @Test
    fun `V2 - adapter A connected and released, B built and connected - A's queued results open nothing`() {
        val a = adapter()
        a.connect()
        ready()
        a.release()
        val b = adapter()
        b.connect()
        val (old, current) = drivers
        assertFalse(DriverHooks.linkClosed, "B's connect lowered the veto")
        old.callbacks.forEach {
            assertTrue(old.refusedAtOwnerCheck(it), "a callback of released adapter A got past the owner check")
        }
        assertTrue(current.reachesPinCheck(), "control: B's own callback passes the owner check")
    }

    @Test
    fun `V2 - an adapter that was replaced but not released opens nothing either`() {
        val a = adapter()
        a.connect()
        val b = adapter()
        b.connect()
        val (old, current) = drivers
        old.callbacks.forEach { assertTrue(old.refusedAtOwnerCheck(it)) }
        assertTrue(current.reachesPinCheck())
    }

    @Test
    fun `V2 - a released or replaced adapter's connect calls no connectById and stays released`() {
        val a = adapter()
        a.connect()
        a.release()
        val released = drivers.single().names().size
        a.connect()
        assertEquals(GlassesTextState.RELEASED, a.state.value)
        assertEquals(released, drivers.single().names().size, "a released adapter called its driver")
        assertTrue(DriverHooks.linkClosed, "a released adapter lowered the veto")

        val b = adapter()
        val c = adapter()
        b.connect()
        assertEquals(GlassesTextState.RELEASED, b.state.value)
        assertFalse("connectBonded" in drivers[1].names(), "a replaced adapter called connectById")
        assertTrue(DriverHooks.linkClosed, "a replaced adapter lowered the veto")
        c.connect()
        assertFalse(DriverHooks.linkClosed)
    }

    @Test
    fun `V4 - connect, release and the driver's disconnect run on the main looper, from any calling thread`() {
        val main = TestHooks.mainThread().also { mains += it }
        val glasses = adapter(main)
        val caller = Thread { glasses.connect() }.apply { name = "caller" }
        caller.start()
        caller.join()
        TestHooks.drain(main)
        ready()
        val releaser = Thread { glasses.release() }.apply { name = "caller" }
        releaser.start()
        releaser.join()
        TestHooks.drain(main)
        val events = drivers.single().events
        assertEquals(listOf("connectBonded", "sendShutdown", "disconnect"), events.map { it.name })
        events.forEach { assertEquals("main-test", it.thread, "${it.name} did not run on the main looper") }
    }

    @Test
    fun `V4 - a scan body queued on the main looper before release opens no client`() {
        val main = TestHooks.mainThread().also { mains += it }
        val glasses = adapter(main)
        glasses.connect()
        TestHooks.drain(main)
        ready()
        val hold = CountDownLatch(1)
        val opened = mutableListOf<Boolean>()
        main.execute { hold.await() }
        main.execute { opened += drivers.single().scanResult(drivers.single().ownCallback()) }
        glasses.release() // from the test thread; the scan body was queued first and runs after the veto is up
        hold.countDown()
        TestHooks.drain(main)
        assertEquals(listOf(false), opened, "the queued scan body opened a client after release()")
        assertEquals(listOf("connectBonded", "sendShutdown", "disconnect"), drivers.single().names())
    }
}
