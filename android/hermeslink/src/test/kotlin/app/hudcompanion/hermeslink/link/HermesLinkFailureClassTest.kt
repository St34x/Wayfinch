// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.session.SessionIo
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.hermeslink.link.state.LinkHop
import app.hudcompanion.hermeslink.link.state.LinkNetwork
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.state.MARKED
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import kotlinx.coroutines.Dispatchers
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.concurrent.thread

/**
 * T1.393 over the facade (ARC-2, UX-LINK-27, UX-LINK-30): the cause `onFailure` reports and the network view become
 * the status's failure class, three unmarked `403`s in a row make the refused run, and no class revokes, wipes the
 * token or the trust, sets the revoked flag or ends the backoff. Fake clock, waits run by hand.
 */
class HermesLinkFailureClassTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }
    private val made = mutableListOf<HermesLink>()

    @AfterEach
    fun tearDown() {
        made.forEach { link -> thread(isDaemon = true, name = "class-stop") { link.stop() }.join(STOP_MS) }
        rig.close()
    }

    @Test
    fun `each cause and network view is its own class, nothing is wiped and the next wait is armed`() {
        val table =
            listOf(
                Triple(UnknownHostException("server.example"), LinkNetwork.VALIDATED, LinkHop.DNS),
                Triple(SSLPeerUnverifiedException("pin"), LinkNetwork.VALIDATED, LinkHop.UNVERIFIED),
                Triple(untrustedPath(), LinkNetwork.VALIDATED, LinkHop.UNVERIFIED),
                Triple(IOException("reset"), LinkNetwork.VALIDATED, LinkHop.UNREACHABLE),
                Triple(UnknownHostException("server.example"), LinkNetwork.NONE, LinkHop.NO_NETWORK),
                Triple(IOException("reset"), LinkNetwork.PORTAL, LinkHop.PORTAL),
            )
        val cause = AtomicReference<Throwable>()
        val network = AtomicReference(LinkNetwork.VALIDATED)
        val waits = ManualWaits()
        val link = failing(waits, cause, network)
        table.forEachIndexed { i, (thrown, net, hop) ->
            cause.set(thrown)
            network.set(net)
            if (i == 0) link.start() else waits.runNext()
            waits.awaitDelays(i + 1)
            assertEquals(LinkStatus(started = true, hop = hop), link.state.value, "$thrown on $net")
        }
        assertEquals(table.size, waits.delays.size, "a class ended the backoff")
        assertKept()
    }

    @Test
    fun `three unmarked 403 in a row make the refused run, another end resets it, a welcome clears it`() {
        repeat(2) { unmarked() }
        rig.refuse(HTTP_SERVER_ERROR)
        repeat(DENIED_IN_ROW_REFUSED) { unmarked() }
        rig.script { it.send(Frames.welcome(0)) }
        rig.link.start()
        val seen =
            (1..RUN_ATTEMPTS).map { i ->
                rig.waits.awaitDelays(i)
                val status = rig.link.state.value
                rig.waits.runNext()
                Triple(status.state, status.hop, status.deniedInRow)
            }
        val denied = { n: Int -> Triple(LinkState.ACCESS_DENIED, LinkHop.DENIED, n) }
        val other = Triple(LinkState.NO_CONNECTION, LinkHop.UNREACHABLE, 0)
        assertEquals(listOf(denied(1), denied(2), other, denied(1), denied(2), denied(3)), seen)
        awaitConnected()
        assertEquals(LinkStatus(connected = true, started = true), rig.link.state.value)
        assertKept()
    }

    private fun unmarked() = rig.refuse(HTTP_FORBIDDEN, "Content-Type" to "text/plain", body = MARKED)

    private fun untrustedPath() = SSLHandshakeException("PKIX").apply { initCause(CertificateException("path")) }

    private fun assertKept() {
        assertTrue(rig.tokens.load() is TokenLoad.Present, "token kept")
        assertTrue(rig.trust.load() is TrustLoad.Trusted, "trust kept")
        assertFalse(rig.wiring.flag.isSet(), "no revoked flag")
    }

    private fun awaitConnected() {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (!rig.link.state.value.connected && System.nanoTime() < until) Thread.sleep(POLL_MS)
        check(rig.link.state.value.connected) { "never connected: ${rig.link.state.value}" }
    }

    /** A facade over the rig's stores whose every `open` fails at once with [cause], on the [network] view. */
    private fun failing(
        waits: ManualWaits,
        cause: AtomicReference<Throwable>,
        network: AtomicReference<LinkNetwork>,
    ): HermesLink {
        val io =
            SessionIo(open = { plan, listener ->
                NoSocket(plan.request).also { listener.onFailure(it, cause.get(), null) }
            })
        val inputs = { LinkInputs(rig.trust.load(), rig.tokens.load(), rig.identity) }
        val wiring = RevokeWiring(rig.prefs.prefs, rig.tokens, RevocationLog { })
        val source = LinkSource(inputs, rig.tls.planner()) { network.get() }
        val parts = LinkParts(source, wiring, Frames.hello, SessionLog { })
        val timing = LinkTiming({ 0L }, { 0.0 }, waits, Dispatchers.Default).also { it.sessionIo = io }
        return HermesLink(parts, timing).also { made += it }
    }

    private companion object {
        const val HTTP_FORBIDDEN = 403
        const val HTTP_SERVER_ERROR = 500
        const val RUN_ATTEMPTS = 6
        const val STOP_MS = 5_000L
        const val POLL_MS = 20L
        const val WAIT_S = 5L
    }
}

/** The socket OkHttp hands back when it failed before any byte went out: it sends nothing. */
private class NoSocket(
    private val request: Request,
) : WebSocket {
    override fun request(): Request = request

    override fun queueSize(): Long = 0

    override fun send(text: String): Boolean = false

    override fun send(bytes: ByteString): Boolean = false

    override fun close(
        code: Int,
        reason: String?,
    ): Boolean = false

    override fun cancel() = Unit
}
