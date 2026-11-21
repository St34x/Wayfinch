// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.RefuseReason
import app.hudcompanion.protocol.generated.MsgOutBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The facade on the wire (MockWebServer, TLS): the floor, `4410`, and the "no attempt, nothing wiped" rows. */
class HermesLinkWireTest {
    @TempDir
    lateinit var dir: File

    private var rig: LinkRig? = null

    private fun rig(now: Instant = Instant.now()) = LinkRig(dir, now).also { rig = it }

    @AfterEach
    fun tearDown() {
        rig?.close()
    }

    @Test
    fun `the delivered floor is kept across stop and start, the next hello carries it`() {
        val fx = rig()
        val got = LinkedBlockingQueue<MsgOutBody>()
        val collecting = CoroutineScope(Dispatchers.Default).launch { fx.link.messages.collect { got.add(it) } }
        fx.script {
            it.send(Frames.welcome(7))
            it.send(Frames.msgOut(7))
        }
        fx.link.start()
        assertNotNull(
            got.poll(WAIT, TimeUnit.SECONDS),
            "msg.out 7 reaches messages: hellos=${fx.hellos.size} state=${fx.link.state.value}",
        )
        fx.stopWithin()
        Thread.sleep(SETTLE_MS)
        fx.script { it.send(Frames.welcome(8)) }
        fx.link.start()
        fx.waitForHellos(2)
        collecting.cancel()
        assertTrue("\"lastAckedSeq\":0" in fx.hellos[0], fx.hellos[0])
        assertTrue("\"lastAckedSeq\":7" in fx.hellos[1], fx.hellos[1])
    }

    @Test
    fun `close 4410 reconnects at once and the wait comes from the backoff as zero`() {
        val fx = rig()
        fx.script {
            it.send(Frames.welcome(0))
            it.close(CLOSE_4410, "")
        }
        fx.script { it.send(Frames.welcome(0)) }
        fx.link.start()
        fx.waits.awaitDelays(1)
        assertEquals(Duration.ZERO, fx.waits.delays[0])
        fx.waits.runNext()
        fx.waitForHellos(2)
    }

    /**
     * SAT-PL-55 through the facade. `DeviceKeys` is not wired in T1.24h (the rig hands the planner its identity), so
     * this test does not assert the identity is kept; the real-`DeviceKeys` row is T1.23e's ("SAT-PL-55 with the real
     * `DeviceKeys`").
     */
    @Test
    fun `the notAfter re-enrol path makes no attempt and wipes nothing`() {
        val fx = rig(now = Instant.now().plus(Duration.ofDays(2)))
        fx.link.start()
        assertEquals(LinkState.REENROL, fx.link.state.value.state)
        assertEquals(0, fx.tls.dnsCalls.get())
        assertEquals(0, fx.tls.server.requestCount)
        assertTrue(fx.tokens.load() is TokenLoad.Present)
        assertTrue(fx.trust.load() is TrustLoad.Trusted)
        assertEquals(false, fx.wiring.flag.isSet())
    }

    @Test
    fun `a missing token or an unreadable trust record gives an error state, no DNS, nothing wiped`() {
        val fx = rig()
        fx.tokens.wipe()
        fx.link.start()
        assertEquals(RefuseReason.TOKEN_MISSING, fx.link.state.value.refused)
        assertTrue(fx.trust.load() is TrustLoad.Trusted)
        fx.stopWithin()
        fx.tokens.save(fx.tls.token)
        fx.damageTrust()
        fx.link.start()
        assertEquals(RefuseReason.TRUST_UNREADABLE, fx.link.state.value.refused)
        assertTrue(fx.tokens.load() is TokenLoad.Present)
        assertEquals(0, fx.tls.dnsCalls.get())
        assertEquals(0, fx.tls.server.requestCount)
        assertEquals(false, fx.wiring.flag.isSet())
    }

    @Test
    fun `N-3 trust missing, then a token unreadable with the canary armed - no DNS, no socket, nothing wiped`() {
        val fx = rig()
        assertTrue(File(dir, "trust.bin").delete())
        fx.link.start()
        assertEquals(RefuseReason.TRUST_MISSING, fx.link.state.value.refused)
        assertTrue(fx.link.state.value.isError)
        assertTrue(fx.tokens.load() is TokenLoad.Present, "token kept")
        fx.stopWithin()
        fx.trust.save(TrustLoad.Trusted(fx.tls.origin(fx.tls.server), listOf(fx.tls.rootPin())))
        File(dir, "token.bin").writeBytes(ByteArray(DAMAGED))
        assertNotNull(fx.prefs.raw("link_canary"), "canary armed")
        fx.link.start()
        assertEquals(RefuseReason.TOKEN_UNREADABLE, fx.link.state.value.refused)
        assertTrue(fx.link.state.value.isError)
        assertTrue(fx.trust.load() is TrustLoad.Trusted, "trust kept")
        assertEquals(DAMAGED, File(dir, "token.bin").length().toInt(), "the unreadable token is not wiped")
        assertEquals(0, fx.tls.dnsCalls.get())
        assertEquals(0, fx.tls.socketCalls.get())
        assertEquals(0, fx.tls.server.requestCount)
        assertEquals(false, fx.wiring.flag.isSet())
    }

    private companion object {
        const val DAMAGED = 40
        const val WAIT = 5L
        const val SETTLE_MS = 500L
        const val CLOSE_4410 = 4410
    }
}
