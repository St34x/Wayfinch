// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * T1.23k on a device: the screen reads only `intent.data`, shows "Enrol at <host>" of the one parser output, enables
 * the tap only after the start-up check returned, and one tap starts one attempt with that same payload. The starter
 * is the `internal` test hook: the shipped `HARDWARE` policy refuses the emulator's keys, so the facade itself never
 * sends here; this one posts to `parsed.origin + /enroll` of the payload the screen hands it (MockWebServer, TLS).
 */
class EnrolEntryInstrumentedTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val serverCert = HeldCertificate.Builder().addSubjectAlternativeName(HOST).build()
    private val server = MockWebServer()
    private lateinit var starter: PostingStarter

    @Before
    fun setUp() {
        val serverSide = HandshakeCertificates.Builder().heldCertificate(serverCert).build()
        server.useHttps(serverSide.sslSocketFactory(), false)
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(UNAVAILABLE)
            }
        server.start(InetAddress.getByName(HOST), 0)
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(serverCert.certificate).build()
        // HTTP/1.1, so the recorded request carries the Host header the row compares with the shown host
        val client =
            OkHttpClient
                .Builder()
                .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
                .protocols(listOf(Protocol.HTTP_1_1))
                .build()
        starter = PostingStarter(client)
        EnrolStarter.testStarter = starter
    }

    @After
    fun tearDown() {
        EnrolStarter.testStarter = null
        server.shutdown()
    }

    @Test
    fun satPl40_aParsedLinkShowsTheHostAndOnlyOneTapSendsOneRequest() {
        val link = link(origin())
        ActivityScenario.launch<EnrollActivity>(view(link)).use { screen ->
            awaitReady(screen)
            assertTrue(shown(screen).toString(), enrolAt(link) in shown(screen))
            Thread.sleep(QUIET_MS)
            assertEquals("requests before the tap", 0, server.requestCount)
            tap(screen)
            assertNotNull("no request after the tap", server.takeRequest(WAIT_S, TimeUnit.SECONDS))
            tap(screen)
            Thread.sleep(SETTLE_MS)
            assertEquals("requests after two taps", 1, server.requestCount)
        }
    }

    @Test
    fun satPl41_extrasAndClipDataChangeNothingAndSendNothing() {
        val link = link(origin())
        val plain =
            ActivityScenario.launch<EnrollActivity>(view(link)).use { screen ->
                awaitReady(screen)
                shown(screen)
            }
        val other = link("https://example.invalid")
        val loaded =
            view(link)
                .putExtra("code", "T123kOtherCodeAbCdEfGh")
                .putExtra("url", "https://example.invalid")
                .putExtra("autoSend", true)
                .apply { clipData = ClipData.newPlainText("enrol", other) }
        ActivityScenario.launch<EnrollActivity>(loaded).use { screen ->
            awaitReady(screen)
            assertEquals("the extras intent shows another screen", plain, shown(screen))
            Thread.sleep(SETTLE_MS)
        }
        assertEquals("requests from the extras intent", 0, server.requestCount)
        assertEquals("attempts from the extras intent", emptyList<EnrolmentPayload.Parsed>(), starter.started)
    }

    @Test
    fun samePayload_theShownHostIsTheParsedHostAndTheOneRequestGoesToItsOrigin() {
        val link = link(origin())
        val parsed = EnrolmentPayload.parse(link) as EnrolmentPayload.Parsed
        ActivityScenario.launch<EnrollActivity>(view(link)).use { screen ->
            awaitReady(screen)
            assertEquals(target.getString(R.string.app_enrol_at, parsed.host), onScreen(screen) { button(it)?.text })
            tap(screen)
            val request = server.takeRequest(WAIT_S, TimeUnit.SECONDS)
            assertNotNull("no request to the shown host", request)
            assertEquals("/enroll", request?.path)
            assertEquals("${parsed.host}:${server.port}", request?.getHeader("Host"))
            Thread.sleep(SETTLE_MS)
            assertEquals(1, server.requestCount)
            assertEquals("the attempt got another payload", listOf(parsed), starter.started.toList())
        }
    }

    @Test
    fun startupCheck_theTapIsDisabledUntilTheCheckReturned() {
        starter.gate = CountDownLatch(1)
        val link = link(origin())
        ActivityScenario.launch<EnrollActivity>(view(link)).use { screen ->
            eventually("the host before the check") { enrolAt(link) in shown(screen) }
            tap(screen)
            Thread.sleep(SETTLE_MS)
            assertEquals("a tap before the check returned sent", 0, server.requestCount)
            assertEquals(emptyList<EnrolmentPayload.Parsed>(), starter.started)
            starter.gate.countDown()
            awaitReady(screen)
            Thread.sleep(SETTLE_MS)
            assertEquals("the early tap sent once the check returned", 0, server.requestCount)
            assertEquals(emptyList<EnrolmentPayload.Parsed>(), starter.started)
            tap(screen)
            assertNotNull("no request after the check", server.takeRequest(WAIT_S, TimeUnit.SECONDS))
            Thread.sleep(SETTLE_MS)
            assertEquals("requests after the one enabled tap", 1, server.requestCount)
        }
    }

    @Test
    fun inProgress_aPendingMarkerShowsAlreadyInProgressAndSendsNothing() {
        starter.pending = true
        ActivityScenario.launch<EnrollActivity>(view(link(origin()))).use { screen ->
            val text = target.getString(R.string.app_enrol_in_progress)
            eventually("the in-progress text") { text in shown(screen) }
            tap(screen)
            Thread.sleep(SETTLE_MS)
            assertFalse("an enabled tap while in progress", onScreen(screen) { button(it)?.isEnabled == true })
        }
        assertEquals(0, server.requestCount)
        assertEquals(emptyList<EnrolmentPayload.Parsed>(), starter.started)
    }

    @Test
    fun entryThrows_theScreenShowsTheStorageErrorAndDoesNotCrash() {
        starter.checkThrows = IllegalStateException(PLANTED)
        ActivityScenario.launch<EnrollActivity>(view(link(origin()))).use { screen ->
            val text = target.getString(R.string.app_enrol_storage_error)
            eventually("the storage error text") { text in shown(screen) }
            assertFalse("the exception message on screen", shown(screen).any { PLANTED in it })
            tap(screen)
            Thread.sleep(SETTLE_MS)
            assertEquals(Lifecycle.State.RESUMED, screen.state)
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun notUsable_aLinkThatDoesNotParseShowsTheFixedTextAndSendsNothing() {
        ActivityScenario.launch<EnrollActivity>(view("wayfinch://enroll#bad!")).use { screen ->
            val text = target.getString(R.string.app_enrol_not_usable)
            eventually("the not-usable text") { text in shown(screen) }
            tap(screen)
            Thread.sleep(SETTLE_MS)
        }
        assertEquals(0, server.requestCount)
        assertEquals(emptyList<EnrolmentPayload.Parsed>(), starter.started)
    }

    private fun origin(): String = "https://$HOST:${server.port}"

    private fun view(link: String): Intent =
        Intent(target, EnrollActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(link))

    private fun enrolAt(link: String): String =
        target.getString(R.string.app_enrol_at, (EnrolmentPayload.parse(link) as EnrolmentPayload.Parsed).host)

    private fun awaitReady(screen: ActivityScenario<EnrollActivity>) =
        eventually("an enabled Enrol tap") { onScreen(screen) { button(it)?.isEnabled == true } }

    private fun <T> onScreen(
        screen: ActivityScenario<EnrollActivity>,
        read: (Activity) -> T,
    ): T {
        val out = AtomicReference<T>()
        screen.onActivity { out.set(read(it)) }
        return out.get()
    }

    private fun shown(screen: ActivityScenario<EnrollActivity>): List<String> =
        onScreen(screen) { views(it.window.decorView).filterIsInstance<TextView>().map { v -> v.text.toString() } }

    private fun button(activity: Activity): Button? =
        views(activity.window.decorView).filterIsInstance<Button>().firstOrNull()

    private fun views(root: View): List<View> {
        val children = if (root is ViewGroup) (0 until root.childCount).map { root.getChildAt(it) } else emptyList()
        return listOf(root) + children.flatMap { views(it) }
    }

    /** A real tap through `onTouchEvent`, so a disabled button does not click. */
    private fun tap(screen: ActivityScenario<EnrollActivity>) =
        screen.onActivity { activity ->
            val button = button(activity) ?: return@onActivity
            val now = SystemClock.uptimeMillis()
            val x = button.width / 2f
            val y = button.height / 2f
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(now, now, action, x, y, 0)
                button.dispatchTouchEvent(event)
                event.recycle()
            }
        }

    private fun eventually(
        what: String,
        holds: () -> Boolean,
    ) {
        val end = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(WAIT_S)
        while (!holds()) {
            check(SystemClock.uptimeMillis() < end) { "never: $what" }
            Thread.sleep(POLL_MS)
        }
    }

    /** Posts to `parsed.origin + /enroll` of the payload the screen hands over; counts every attempt. */
    private class PostingStarter(
        private val client: OkHttpClient,
    ) : EnrolStarter {
        @Volatile var gate = CountDownLatch(0)

        @Volatile var pending = false

        @Volatile var checkThrows: RuntimeException? = null
        val started = CopyOnWriteArrayList<EnrolmentPayload.Parsed>()

        override fun startupCheck(): EnrolResult? {
            checkThrows?.let { throw it }
            check(gate.await(WAIT_S, TimeUnit.SECONDS)) { "the check was never released" }
            return null
        }

        override fun inProgress(): Boolean = pending

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult {
            started += parsed
            val post =
                Request
                    .Builder()
                    .url(parsed.origin + "/enroll")
                    .post("{}".toRequestBody(JSON))
                    .build()
            runCatching { client.newCall(post).execute().close() }
            return EnrolResult.Failed
        }
    }

    private companion object {
        const val HOST = "localhost"
        const val CODE = "T123kScreenCodeAbCdEfG"
        const val PLANTED = "plantedEntryMessageT123k"
        const val UNAVAILABLE = 503
        const val PIN_BYTES = 32
        const val PIN_BYTE: Byte = 7
        const val WAIT_S = 20L
        const val QUIET_MS = 10_000L
        const val SETTLE_MS = 2_000L
        const val POLL_MS = 50L
        val JSON = "application/json".toMediaType()

        /** A `wayfinch://enroll#…` link for [origin] with one well-formed pin and the fixed code. */
        fun link(origin: String): String {
            val pin = "sha256/" + Base64.getEncoder().encodeToString(ByteArray(PIN_BYTES) { PIN_BYTE })
            val json = """{"version":1,"url":"$origin","code":"$CODE","pins":["$pin"]}"""
            return "wayfinch://enroll#" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
        }
    }
}
