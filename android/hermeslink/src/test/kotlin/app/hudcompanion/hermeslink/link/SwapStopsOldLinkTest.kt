// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.enroll.IdentitySwap.Outcome
import app.hudcompanion.hermeslink.enroll.SwapWorld
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.state.LinkState
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * SEC-SPEC-02 (T1.376a, S3 B1 point 3, E102): given the swap commits B, the old [HermesLink] (built from A's key) is
 * stopped after the commit and before `install` retires A's key: its session is closed by then (the server saw the
 * close), a reconnect wait it had scheduled runs no attempt afterwards (no store read, no hello), the owner hands out
 * no link while the commit record is on disk, and after the swap the next ask builds a new link. The real
 * [IdentitySwap] over [SwapWorld], the real [LinkOwner] and a real [HermesLink] over the TLS rig.
 */
class SwapStopsOldLinkTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }
    private val world = SwapWorld()
    private val builds = AtomicInteger()
    private val owner by lazy {
        LinkOwner(
            OwnerPorts(
                offMain = { true },
                debuggable = false,
                alias = { "hermeslink-a" },
                token = { TokenLoad.Present(Token("planted-token")) },
                trust = { SwapWorld.trusted(SwapWorld.OLD_ORIGIN) },
                revoked = { false },
                startupCheck = {},
                log = {},
                swapping = { world.record != null },
            ),
            OwnerHooks<HermesLink>(
                build = { rig.link.also { builds.incrementAndGet() } },
                stop = HermesLink::stop,
                isRevoked = { it.state.value.state == LinkState.REVOKED },
                onRevoked = { _, _ -> },
            ),
        ).also { o -> world.links.onStop { o.retire { it.stop(retire = true) } } }
    }

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    @Test
    fun `SEC-SPEC-02 the old session is closed before install retires the old key`() {
        val closed = CountDownLatch(1)
        rig.tls.server.enqueue(MockResponse().withWebSocketUpgrade(welcomeThenWatch(closed)))
        val link = checkNotNull(owner.link())
        link.start()
        rig.waitForHellos(1)
        var closedAtInstall = false
        var ownerAtInstall: HermesLink? = rig.link
        world.onInstall = {
            closedAtInstall = closed.await(WAIT_S, TimeUnit.SECONDS)
            ownerAtInstall = owner.link()
        }
        assertEquals(Outcome.SWAPPED, world.swap().commit(SwapWorld.newIdentity()))
        assertTrue(closedAtInstall, "the old session was not closed before install")
        assertNull(ownerAtInstall, "the owner handed out a link while the commit record was on disk")
        val stop = world.order.indexOf("stop_old")
        assertTrue(stop > world.order.indexOf("commit") && stop < world.order.indexOf("install"), "${world.order}")
        assertFalse(rig.link.state.value.connected)
        assertNotNull(owner.link(), "after the swap the next ask builds the link of the new key")
        assertEquals(2, builds.get())
    }

    @Test
    fun `SEC-SPEC-02 a reconnect wait of the old link runs no attempt after the commit`() {
        rig.script {
            it.send(Frames.welcome(0))
            it.close(CLOSE_REPLACED, "")
        }
        rig.script { it.send(Frames.welcome(0)) }
        checkNotNull(owner.link()).start()
        rig.waits.awaitDelays(1)
        val reads = rig.inputReads.get()
        assertEquals(Outcome.SWAPPED, world.swap().commit(SwapWorld.newIdentity()))
        while (rig.waits.pending() > 0) rig.waits.runNext()
        Thread.sleep(SETTLE_MS)
        assertEquals(reads, rig.inputReads.get(), "an attempt read the stores after the commit")
        assertEquals(1, rig.hellos.size, "an attempt with the old key reached the server after the commit")
    }

    @Test
    fun `SEC-SPEC-02 a stop hook that throws keeps the old key and the swap finishes at the next start`() {
        world.links.onStop { error("planted") }
        assertEquals(Outcome.UNFINISHED, world.swap().commit(SwapWorld.newIdentity()))
        assertTrue(SwapWorld.OLD_ALIAS in world.aliases, "the old key was retired while its link may run")
        assertFalse("install" in world.order)
    }

    private fun welcomeThenWatch(closed: CountDownLatch) =
        object : WebSocketListener() {
            override fun onOpen(
                webSocket: WebSocket,
                response: Response,
            ) = Unit

            override fun onMessage(
                webSocket: WebSocket,
                text: String,
            ) {
                if ("\"type\":\"hello\"" in text) {
                    rig.hellos.add(text)
                    webSocket.send(Frames.welcome(0))
                }
            }

            override fun onClosing(
                webSocket: WebSocket,
                code: Int,
                reason: String,
            ) {
                closed.countDown()
                webSocket.close(code, null)
            }
        }

    private companion object {
        const val CLOSE_REPLACED = 4409
        const val WAIT_S = 5L
        const val SETTLE_MS = 300L
    }
}
