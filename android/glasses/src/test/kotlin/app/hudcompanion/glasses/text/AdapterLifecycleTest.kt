// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** One live adapter per process, one connect per link, and a release that lands inside a running connect. */
class AdapterLifecycleTest {
    private val drivers = CopyOnWriteArrayList<FakeTextDriver>()
    private val mains = mutableListOf<ExecutorService>()
    private val named = ConcurrentHashMap<String, FakeTextDriver>()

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
    fun `a second connect while connecting or connected opens no new clients`() {
        val glasses = adapter()
        glasses.connect()
        assertEquals(GlassesTextState.CONNECTING, glasses.state.value)
        glasses.connect()
        ready()
        glasses.connect()
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value)
        assertEquals(listOf("connectBonded"), drivers.single().names())
    }

    @Test
    fun `after an error a connect disconnects the driver first, then starts again`() {
        val glasses = adapter()
        glasses.connect()
        checkNotNull(DriverHooks.listener).connectStopped()
        assertEquals(GlassesTextState.ERROR, glasses.state.value)
        glasses.connect()
        assertEquals(listOf("connectBonded", "stopScan", "disconnect", "connectBonded"), drivers.single().names())
        assertFalse(DriverHooks.linkClosed, "the retry's connectById lowers the veto again")
        assertEquals(GlassesTextState.CONNECTING, glasses.state.value)
    }

    @Test
    fun `an error without a bonded pair stays retryable`() {
        val glasses = adapter()
        val driver = drivers.single().apply { bonded = false }
        glasses.connect()
        assertEquals(GlassesTextState.ERROR, glasses.state.value)
        driver.bonded = true
        glasses.connect()
        assertEquals(listOf("disconnect", "connectBonded"), driver.names())
        assertEquals(GlassesTextState.CONNECTING, glasses.state.value)
    }

    @Test
    fun `a connect on a released adapter leaves it RELEASED and calls nothing`() {
        val glasses = adapter()
        glasses.release()
        val names = drivers.single().names()
        glasses.connect()
        assertEquals(GlassesTextState.RELEASED, glasses.state.value)
        assertEquals(names, drivers.single().names())
    }

    @Test
    fun `two adapters built at once on two threads hand the hooks over one after the other`() {
        val inside = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val built = CopyOnWriteArrayList<String>()
        // each adapter and driver is kept under the name its own thread and factory gave it, never by append order
        val adapters = ConcurrentHashMap<String, G2GlassesText>()
        val first =
            thread {
                adapters["A"] =
                    build("A", built) {
                        inside.countDown()
                        proceed.await(WAIT_S, TimeUnit.SECONDS)
                    }
            }
        assertTrue(inside.await(WAIT_S, TimeUnit.SECONDS))
        val second = thread { adapters["B"] = build("B", built) {} }
        second.join(OVERLAP_MS)
        assertEquals(emptyList<String>(), built, "B built its driver while A was inside its hand-over")
        proceed.countDown()
        first.join(WAIT_S * MS_PER_S)
        second.join(WAIT_S * MS_PER_S)
        assertEquals(listOf("A", "B"), built)
        val a = adapters.getValue("A")
        val b = adapters.getValue("B")
        assertSame(b, G2GlassesText.current)
        assertEquals(GlassesTextState.RELEASED, a.state.value, "B released A")
        val aDriver = named.getValue("A")
        val bDriver = named.getValue("B")
        aDriver.callbacks.forEach { assertTrue(aDriver.refusedAtOwnerCheck(it)) }
        b.connect()
        assertTrue(bDriver.reachesPinCheck(), "the listener is B's")
    }

    /** An adapter whose factory runs [during] first, then records [name] in [built] and its driver in [named]. */
    private fun build(
        name: String,
        built: MutableList<String>,
        during: () -> Unit,
    ): G2GlassesText =
        G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) {
            during()
            built += name
            FakeTextDriver().also { named[name] = it }
        }

    @Test
    fun `the factory runs before the adapter is published, and the next adapter shuts down its driver`() {
        val a = adapter()
        var seen: G2GlassesText? = null
        val b =
            G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) {
                seen = G2GlassesText.current
                FakeTextDriver().also { drivers += it }
            }
        assertSame(a, seen, "B was published before its driver was built")
        assertSame(b, G2GlassesText.current)
        adapter()
        assertEquals(listOf("sendShutdown", "disconnect"), drivers[1].names(), "C shut down B's own driver")
    }

    @Test
    fun `a new adapter releases the old one first, so the old one's late release changes nothing`() {
        val a = adapter()
        a.connect()
        ready()
        val b = adapter() // the new screen starts before the old one's onDestroy
        val (old, current) = drivers
        assertEquals(listOf("connectBonded", "sendShutdown", "disconnect"), old.names(), "A shut down before B")
        assertTrue(current.linkClosedAtBuild, "A's shutdown and B's own veto were done before B's driver existed")
        b.connect()
        ready()
        a.release() // the old screen's onDestroy
        assertEquals(listOf("connectBonded", "sendShutdown", "disconnect"), old.names(), "a second shutdown of A")
        assertFalse(DriverHooks.linkClosed, "A's late release raised the veto under B")
        assertEquals(GlassesTextState.CONNECTED, b.state.value)
        assertEquals(GlassesTextState.RELEASED, a.state.value)
        assertTrue(current.reachesPinCheck(), "B's own reconnect still gets past the veto and the owner check")
    }

    @Test
    fun `a release that lands inside a running connect is refused at the owner check`() {
        val main = TestHooks.mainThread().also { mains += it }
        val glasses = adapter(main)
        val driver = drivers.single()
        val inside = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val opened = mutableListOf<Boolean>()
        driver.beforeLower = {
            inside.countDown()
            proceed.await(WAIT_S, TimeUnit.SECONDS)
        }
        // as G2.connectById: the veto went down after release() raised it, then startScan opens on the same thread
        driver.afterLower = { opened += driver.scanResult(driver.ownCallback()) }
        glasses.connect()
        assertTrue(inside.await(WAIT_S, TimeUnit.SECONDS))
        glasses.release() // from the test thread while main sits inside connectBonded
        proceed.countDown()
        TestHooks.drain(main)
        assertEquals(listOf(false), opened, "the own callback opened a client after release()")
        val refusal = TestHooks.logLines.first { it.startsWith("G2: connect ") }
        assertEquals(FakeTextDriver.VETO, refusal, "refused by the owner check")
        assertEquals(GlassesTextState.RELEASED, glasses.state.value)
        assertEquals(listOf("connectBonded", "sendShutdown", "disconnect"), driver.names())
    }

    private companion object {
        const val WAIT_S = 5L
        const val OVERLAP_MS = 300L
        const val MS_PER_S = 1000L
    }
}
