// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import android.content.SharedPreferences
import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.Sealer
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.HermesLink
import app.hudcompanion.hermeslink.link.LinkParts
import app.hudcompanion.hermeslink.link.LinkSource
import app.hudcompanion.hermeslink.link.LinkTiming
import app.hudcompanion.hermeslink.link.WaitScheduler
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.hermeslink.link.session.HelloInfo
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.hermeslink.link.tls.LinkClientFactory
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import app.hudcompanion.hermeslink.link.tls.LinkPlanner
import app.hudcompanion.protocol.generated.HelloGlasses
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.lang.reflect.Proxy
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.CoroutineContext

/**
 * Overlapping starts must not stop the one link, checked on the REAL classes: the real [ProtoController] on the real
 * `Dispatchers.IO` (as `ProtoProcess` builds it), the real [HermesProtoLink] (a new wrapper per lookup, as
 * `ProtoProcess` does) over one real `HermesLink` built from its public parts (real revocation wiring and planner; the
 * stores read as empty, so no socket is ever opened). The interleaving is forced by latches: the first `start()` is
 * held inside the link's store read (after `running` is set), Stop and Start run, the second `start()` returns, then
 * the first is released. The last request is Start, so the link must end running. The link's private `running` flag
 * is read by reflection (it is the ground truth of "service up, session closed").
 */
class ProtoControllerRealLinkStartTest {
    @TempDir
    lateinit var dir: File

    private val gate = CountDownLatch(1)
    private val inputsEntered = CountDownLatch(1)
    private val inputsCalls = AtomicInteger()
    private val probes = CopyOnWriteArrayList<Probe>()
    private val firstLookup = CountDownLatch(1)
    private val secondStartReturned = CountDownLatch(1)
    private val main = Executors.newSingleThreadExecutor()
    private val worker = CountingWorker(Dispatchers.IO)
    private lateinit var link: HermesLink

    /**
     * The real `Dispatchers.IO` with a count of the blocks handed to it and not yet returned. A coroutine that suspends
     * and is resumed (a lock handed on) is dispatched again before its first block returns, so the count is zero only
     * when every worker body has run to its end: the deterministic "the controller is done" signal.
     */
    private class CountingWorker(
        private val inner: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        private val lock = ReentrantLock()
        private val idle = lock.newCondition()
        private var count = 0

        fun inFlight(): Int = lock.withLock { count }

        fun awaitIdle(seconds: Long): Boolean =
            lock.withLock {
                var left = TimeUnit.SECONDS.toNanos(seconds)
                while (count != 0 && left > 0) left = idle.awaitNanos(left)
                count == 0
            }

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            lock.withLock { count++ }
            inner.dispatch(
                context,
                Runnable {
                    try {
                        block.run()
                    } finally {
                        lock.withLock {
                            count--
                            idle.signalAll()
                        }
                    }
                },
            )
        }
    }

    /** The production wrapper over the real link, with latches on `start()` / `stop()` returning. */
    private inner class Probe(
        private val real: ProtoLink = HermesProtoLink(link),
    ) : ProtoLink by real {
        val startReturned = CountDownLatch(1)
        val stopped = CountDownLatch(1)

        override fun start() {
            real.start()
            startReturned.countDown()
            if (probes.indexOf(this) == 1) secondStartReturned.countDown()
        }

        override fun stop() {
            real.stop()
            stopped.countDown()
        }
    }

    @AfterEach
    fun close() {
        gate.countDown()
        runCatching { link.stop() }
        main.shutdownNow()
    }

    @Test
    fun `Start Stop Start with the first start held in the store read ends with the real link running`() {
        link = realLink()
        val session = controller()

        session.open { } // C1 on an IO thread: real HermesLink.start sets running, then blocks in the store read
        assertTrue(inputsEntered.await(WAIT_S, TimeUnit.SECONDS), "the first start never reached the store read")
        assertTrue(running(), "instrument check: the link is running while the first start is inside")
        session.close() // Stop: nothing is live yet, nothing is stopped
        session.open { } // C2 on another IO thread: a second lookup, a new wrapper, start() on the same link
        // a serialising fix makes C2 wait for C1, so the window is bounded, never an assumption
        val c2RanInWindow = secondStartReturned.await(WINDOW_S, TimeUnit.SECONDS)
        gate.countDown() // C1's store read returns now
        assertTrue(worker.awaitIdle(WAIT_S), "the worker bodies never finished (in flight: ${worker.inFlight()})")
        assertEquals(0L, secondStartReturned.count, "the second start never returned")

        assertEquals(2, probes.size, "expected one lookup per open")
        assertNotSame(probes[0], probes[1], "each lookup returns a new wrapper, like ProtoProcess")
        assertTrue(
            running(),
            "the last request was Start but the real HermesLink is stopped (c2RanInWindow=$c2RanInWindow " +
                "storeReads=${inputsCalls.get()})",
        )
    }

    @Test
    fun `control - the same Start Stop Start run one after the other ends with the real link running`() {
        link = realLink()
        gate.countDown() // no held start: every step finishes before the next begins
        val session = controller()

        session.open { }
        assertTrue(firstLookup.await(WAIT_S, TimeUnit.SECONDS), "the first lookup never ran")
        assertTrue(probes[0].startReturned.await(WAIT_S, TimeUnit.SECONDS), "first start")
        session.close()
        assertTrue(probes[0].stopped.await(WAIT_S, TimeUnit.SECONDS), "first stop")
        assertFalse(running(), "instrument check: the link is stopped after Stop")
        session.open { }
        assertTrue(secondStartReturned.await(WAIT_S, TimeUnit.SECONDS), "second start")

        assertEquals(2, probes.size, "expected one lookup per open")
        assertEquals(2, inputsCalls.get(), "both starts were real (each read the stores)")
        assertTrue(running(), "sequential Start Stop Start must end running")
    }

    private fun controller(): ProtoController {
        val dispatchers = ProtoDispatchers(main.asCoroutineDispatcher(), worker)
        val glasses = ProtoGlasses({ FakeGlassesText() }, CoroutineScope(SupervisorJob() + dispatchers.main))
        val lookup = {
            Probe().also {
                probes += it
                firstLookup.countDown()
            }
        }
        return ProtoController(lookup, glasses, dispatchers)
    }

    private fun running(): Boolean =
        HermesLink::class.java
            .getDeclaredField("running")
            .apply { isAccessible = true }
            .getBoolean(link)

    /** A real [HermesLink] whose store read is the held step; it never reaches a plan that opens a socket. */
    private fun realLink(): HermesLink {
        val inputs = {
            if (inputsCalls.incrementAndGet() == 1) inputsEntered.countDown()
            gate.await(WAIT_S, TimeUnit.SECONDS)
            LinkInputs(TrustLoad.Missing, TokenLoad.Missing, null)
        }
        val planner = LinkPlanner(LinkClientFactory(), Instant::now)
        val parts =
            LinkParts(
                LinkSource(inputs, planner),
                RevokeWiring(emptyPrefs(), emptyTokens(), RevocationLog { }),
                HelloInfo("0.0.0", "none", HelloGlasses("none", "none")),
                SessionLog { },
            )
        return HermesLink(parts, LinkTiming(waits = WaitScheduler { _, _ -> }))
    }

    /** Preferences that read empty: no flag, no canary, no wipe mark (a first start of an unenrolled app). */
    private fun emptyPrefs(): SharedPreferences =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, _ ->
            check(method.name == "getString") { "unexpected SharedPreferences.${method.name}" }
            null
        } as SharedPreferences

    /** A real `TokenStore` over a file that does not exist (loads `Missing`); its constructors are module-internal. */
    private fun emptyTokens(): TokenStore {
        val sealer =
            object : Sealer {
                override fun seal(plain: ByteArray): ByteArray = error("never used: no token file")

                override fun open(sealed: ByteArray): ByteArray = error("never used: no token file")

                override fun destroy() = Unit
            }
        val fileClass = Class.forName("app.hudcompanion.hermeslink.identity.SealedFile")
        val file =
            fileClass.declaredConstructors
                .first { it.parameterCount == FILE_PARAMS }
                .apply { isAccessible = true }
                .newInstance(File(dir, "token.bin"), sealer, IdentityLog { }, "token")
        return TokenStore::class.java.declaredConstructors
            .first { it.parameterTypes.contentEquals(arrayOf(fileClass)) }
            .apply { isAccessible = true }
            .newInstance(file) as TokenStore
    }

    private companion object {
        const val WAIT_S = 10L
        const val WINDOW_S = 3L
        const val FILE_PARAMS = 4
    }
}
