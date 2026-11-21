// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.TlsFixture
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.WebSocket
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** The T1.24h gate fixes on the facade: the stop race (SEC SF-4), lossless `messages` (SEC SF-6) and `tryAgain()`. */
class HermesLinkFixTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    @Test
    fun `SEC SF-4 a stop while an attempt builds its plan leaves no live connection`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        rig.script { it.send(Frames.welcome(0)) }
        rig.beforeInputs = {
            entered.countDown()
            release.await(WAIT, TimeUnit.SECONDS)
        }
        val starter = thread { rig.link.start() }
        assertTrue(entered.await(WAIT, TimeUnit.SECONDS))
        rig.stopWithin()
        release.countDown()
        starter.join(TimeUnit.SECONDS.toMillis(WAIT))
        Thread.sleep(SETTLE_MS)
        assertNull(rig.link.send("after stop"), "a connection is live after stop()")
        assertFalse(rig.link.state.value.connected)
        assertEquals(0, rig.waits.pending())
    }

    @Test
    fun `SEC SF-6 frames before the first collector and a slow collector lose nothing`() {
        rig.script { ws ->
            ws.send(Frames.welcome(1))
            (1L..FRAMES).forEach { ws.send(Frames.msgOut(it, "m$it")) }
        }
        rig.link.start()
        Thread.sleep(SETTLE_MS)
        val got =
            runBlocking {
                withTimeout(TimeUnit.SECONDS.toMillis(WAIT * 2)) {
                    rig.link.messages
                        .onEach { delay(SLOW_MS) }
                        .map { it.text }
                        .take(FRAMES.toInt())
                        .toList()
                }
            }
        assertEquals((1L..FRAMES).map { "m$it" }, got)
    }

    @Test
    fun `tryAgain grants one attempt after 4401 and none without a new tap`() {
        rig.script { it.close(CLOSE_UNAUTHORIZED, "") }
        rig.script { }
        assertFalse(rig.link.tryAgain(), "not running")
        rig.link.start()
        rig.waitForState(LinkState.REENROL)
        rig.nanos.addAndGet(TimeUnit.SECONDS.toNanos(HOLD_SECONDS))
        assertEquals(0, rig.waits.pending(), "no automatic attempt in REENROL")
        assertEquals(1, rig.tls.server.requestCount)
        assertTrue(rig.link.tryAgain())
        assertFalse(rig.link.tryAgain(), "a second tap before the attempt's decision")
        rig.waitForHellos(2)
        assertEquals(2, rig.tls.server.requestCount)
    }

    @Test
    fun `SEC N-3 a plan with identity B refused while A is live, then 4403 on A - the flag holds A`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reads = AtomicInteger()
        val sockets = LinkedBlockingQueue<WebSocket>()
        rig.script {
            sockets.add(it)
            it.send(Frames.welcome(0))
        }
        rig.beforeInputs = {
            if (reads.getAndIncrement() == 0) {
                entered.countDown()
                release.await(WAIT, TimeUnit.SECONDS)
            }
        }
        val stale = thread { rig.link.start() }
        assertTrue(entered.await(WAIT, TimeUnit.SECONDS))
        rig.stopWithin()
        rig.link.start() // A connects
        rig.waitForHellos(1)
        val a = checkNotNull(rig.identity).leaf
        val aIdentity = rig.identity
        val b = TlsFixture().identity()
        rig.identity = b // the stale attempt plans with B; open refuses it, A is live
        release.countDown()
        stale.join(TimeUnit.SECONDS.toMillis(WAIT))
        rig.identity = aIdentity // T1.376a B1: A is still the stored identity, so the 4403 on A is not stale
        checkNotNull(sockets.poll(WAIT, TimeUnit.SECONDS)).close(CLOSE_REVOKED, "")
        rig.waitForState(LinkState.REVOKED)
        assertEquals(1, rig.tls.server.requestCount, "the plan with B opened nothing")
        assertEquals(spki(a), rig.prefs.raw("revoked_identity"), "B's SPKI is ${spki(b.leaf)}")
    }

    private fun spki(leaf: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(leaf.publicKey.encoded).joinToString("") { "%02x".format(it) }

    private companion object {
        const val CLOSE_REVOKED = 4403
        const val WAIT = 5L
        const val SETTLE_MS = 1500L
        const val SLOW_MS = 5L
        const val FRAMES = 100L
        const val HOLD_SECONDS = 60L
        const val CLOSE_UNAUTHORIZED = 4401
    }
}
