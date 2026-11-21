// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.ActivityManager
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.debug.proto.PrototypeActivity
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import java.net.InetAddress
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.343 acceptance on a device, long: Home during an open link keeps a real TLS WebSocket (25 s client pings, as
 * `LinkClientFactory`) up for the whole run, and so does `dumpsys deviceidle force-idle` plus `step`. The socket is a
 * stand-in session against a local server (a debuggable build has no enrolled link). Off by default: unless the run is
 * filtered to this class or one row (`run.sh --tests <fqcn>#<row>`, T1.348) or sets `soakMinutes`, the tests return at
 * once, because an Assume counts as a failure in the managed-device report. The selected run length is
 * `DEFAULT_MINUTES` (15).
 */
class LinkServiceSoakInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext

    @get:Rule val name = TestName()

    /**
     * T1.348: `soakMinutes` wins; else [DEFAULT_MINUTES] (15) when this class or this row is the filter of the run
     * (`run.sh --tests <fqcn>[#method]` sets the `class` argument, one row per detached start); else 0, so the
     * full device gate never soaks.
     */
    private val minutes: Long
        get() {
            val args = InstrumentationRegistry.getArguments()
            args.getString("soakMinutes")?.toLongOrNull()?.let { return it }
            val picked = args.getString("class")?.split(',').orEmpty()
            val here = javaClass.name
            return if (here in picked || "$here#${name.methodName}" in picked) DEFAULT_MINUTES else 0L
        }
    private val serverCert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    private val server = MockWebServer()
    private lateinit var session: SocketSession

    @Before
    fun setUp() {
        if (minutes <= 0) return
        val serverSide = HandshakeCertificates.Builder().heldCertificate(serverCert).build()
        server.useHttps(serverSide.sslSocketFactory(), false)
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
        server.start(InetAddress.getByName("localhost"), 0)
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(serverCert.certificate).build()
        val client =
            OkHttpClient
                .Builder()
                .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
                .pingInterval(Duration.ofSeconds(PING_S))
                .build()
        session = SocketSession(client, "https://localhost:${server.port}/")
        LinkWish(target).wanted = false
        LinkSessions.testSession = session
    }

    @After
    fun tearDown() {
        runCatching { shell("dumpsys deviceidle unforce") }
        runCatching { LinkService.stop(target) }
        runCatching { server.shutdown() }
        LinkSessions.testSession = null
        LinkWish(target).wanted = false
    }

    @Test
    fun homeFor_soakMinutes_theSocketStaysUpAndTheServiceStaysForeground() {
        if (minutes <= 0) return
        LinkService.startLink(target) // the screen has no link control (T1.345): the test asks as Settings does
        ActivityScenario.launch(PrototypeActivity::class.java).use {
            waitFor("the socket open") { session.opened.get() == 1 }
            home()
            soak("home") {}
        }
    }

    @Test
    fun dozeForceIdleAndStepFor_soakMinutes_theSocketStaysUp() {
        if (minutes <= 0) return
        LinkService.startLink(target) // the screen has no link control (T1.345): the test asks as Settings does
        ActivityScenario.launch(PrototypeActivity::class.java).use {
            waitFor("the socket open") { session.opened.get() == 1 }
            home()
            Thread.sleep(SETTLE_MS)
            val forced = shell("dumpsys deviceidle force-idle")
            assertTrue("not forced into deep idle: $forced", "deep idle" in forced)
            var steps = 0
            soak("doze") {
                if (++steps % STEP_EVERY == 0) shell("dumpsys deviceidle step")
            }
            val state = shell("dumpsys deviceidle get deep").trim()
            assertTrue("never in a deep state at the end: $state", state.isNotEmpty())
        }
    }

    /** Every [TICK_S] seconds for [minutes]: one socket, no failure, no close, the service in the foreground. */
    private fun soak(
        phase: String,
        tick: () -> Unit,
    ) {
        val end = SystemClock.uptimeMillis() + TimeUnit.MINUTES.toMillis(minutes)
        while (SystemClock.uptimeMillis() < end) {
            tick()
            Thread.sleep(TimeUnit.SECONDS.toMillis(TICK_S))
            val where = "$phase, ${(end - SystemClock.uptimeMillis()) / MS_PER_S} s left"
            assertEquals("the socket failed ($where): ${session.last}", 0, session.failed.get())
            assertEquals("the socket closed ($where)", 0, session.closed.get())
            assertEquals("the socket reopened ($where)", 1, session.opened.get())
            assertEquals("the server saw a reconnect ($where)", 1, server.requestCount)
            assertEquals("the session was closed ($where)", 0, session.closes.get())
            assertTrue("no foreground LinkService ($where)", linkServices().singleOrNull()?.foreground == true)
        }
    }

    private fun home() {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        target.startActivity(home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun shell(command: String): String {
        val pfd = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() }
    }

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun linkServices() =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .filter { it.service.className == LinkService::class.java.name }

    private fun waitFor(
        what: String,
        holds: () -> Boolean,
    ) {
        val end = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(WAIT_S)
        while (!holds()) {
            check(SystemClock.uptimeMillis() < end) { "never: $what" }
            Thread.sleep(POLL_MS)
        }
    }

    /** The server link stand-in: `open` upgrades to a WebSocket and counts what the socket does. */
    private class SocketSession(
        private val client: OkHttpClient,
        private val url: String,
    ) : LinkSession {
        val opened = AtomicInteger()
        val failed = AtomicInteger()
        val closed = AtomicInteger()
        val closes = AtomicInteger()

        @Volatile var last: String = ""

        @Volatile private var socket: WebSocket? = null

        override fun open(ended: () -> Unit) {
            val listener =
                object : WebSocketListener() {
                    override fun onOpen(
                        webSocket: WebSocket,
                        response: Response,
                    ) {
                        opened.incrementAndGet()
                    }

                    override fun onFailure(
                        webSocket: WebSocket,
                        t: Throwable,
                        response: Response?,
                    ) {
                        last = t.toString()
                        failed.incrementAndGet()
                    }

                    override fun onClosed(
                        webSocket: WebSocket,
                        code: Int,
                        reason: String,
                    ) {
                        closed.incrementAndGet()
                    }
                }
            socket = client.newWebSocket(Request.Builder().url(url).build(), listener)
        }

        override fun close() {
            closes.incrementAndGet()
            socket?.close(NORMAL, null)
        }
    }

    private companion object {
        const val DEFAULT_MINUTES = 15L
        const val PING_S = 25L
        const val TICK_S = 10L
        const val STEP_EVERY = 3
        const val WAIT_S = 30L
        const val SETTLE_MS = 2_000L
        const val POLL_MS = 100L
        const val MS_PER_S = 1_000L
        const val MAX_SERVICES = 50
        const val NORMAL = 1000
    }
}
