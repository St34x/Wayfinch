// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.state.LinkState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * T1.24h: the tap is granted before a plan is built (SEC SF-9, REV R2-SF2), a plan in progress never
 * overwrites a revocation (SEC SF-9 R10), nothing reaches `messages` after a revocation (SEC N-5, N-10), and the
 * `Dispatchers.Unconfined` guard (REV N-3).
 */
class HermesLinkTapTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    @Test
    fun `R9 a tap outside REENROL reads no store and builds no client`() {
        rig.script { it.send(Frames.welcome(0)) }
        rig.link.start()
        rig.waitForHellos(1)
        val reads = rig.inputReads.get()
        assertFalse(rig.link.tryAgain())
        assertEquals(reads, rig.inputReads.get(), "no store read for a refused tap")
        assertEquals(1, rig.tls.server.requestCount)
    }

    @Test
    fun `R2-SF2 a tap inside a 4409 hold is refused and connects nothing`() {
        rig.script {
            it.send(Frames.welcome(0))
            it.close(CLOSE_REPLACED, "")
        }
        rig.script { it.send(Frames.welcome(0)) }
        rig.link.start()
        rig.waits.awaitDelays(1)
        assertFalse(rig.link.tryAgain())
        Thread.sleep(SETTLE_MS)
        assertEquals(1, rig.tls.server.requestCount)
    }

    @Test
    fun `R10 a tap whose plan is built while the revocation runs leaves the revoked status alone`() {
        rig.script { it.close(CLOSE_UNAUTHORIZED, "") }
        rig.link.start()
        rig.waitForState(LinkState.REENROL)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        rig.beforeInputs = {
            entered.countDown()
            release.await(WAIT_S, TimeUnit.SECONDS)
        }
        var tapped: Boolean? = null
        val tap = thread { tapped = rig.link.tryAgain() }
        assertTrue(entered.await(WAIT_S, TimeUnit.SECONDS))
        rig.wiring.sequence.onSignal(true) // step 1 halts the facade, step 3 wipes the token
        release.countDown()
        tap.join(TimeUnit.SECONDS.toMillis(WAIT_S))
        assertEquals(false, tapped)
        assertNull(rig.link.state.value.refused, "no TOKEN_MISSING over the revocation")
        assertEquals(1, rig.tls.server.requestCount)
    }

    @Test
    fun `N-10 frames received before a revocation are not handed on after it`() {
        rig.script {
            it.send(Frames.welcome(1))
            (1L..FRAMES).forEach { seq -> it.send(Frames.msgOut(seq)) }
            it.close(CLOSE_REVOKED, "")
        }
        rig.link.start()
        rig.waitForState(LinkState.REVOKED)
        val got = runBlocking { withTimeoutOrNull(COLLECT_MS) { rig.link.messages.first() } }
        assertNull(got, "zero frames after the revocation")
    }

    @Test
    fun `LinkTiming refuses Dispatchers_Unconfined`() {
        assertThrows(IllegalArgumentException::class.java) { LinkTiming(dispatcher = Dispatchers.Unconfined) }
    }

    private companion object {
        const val CLOSE_REPLACED = 4409
        const val CLOSE_UNAUTHORIZED = 4401
        const val CLOSE_REVOKED = 4403
        const val FRAMES = 3L
        const val WAIT_S = 5L
        const val SETTLE_MS = 500L
        const val COLLECT_MS = 1000L
    }
}
