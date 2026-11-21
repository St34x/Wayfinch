// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.LinkServiceKit
import app.hudcompanion.service.LinkWish
import app.hudcompanion.shell.ScreenCapture
import app.hudcompanion.ui.HomeFeed
import app.hudcompanion.ui.ShellActivity
import app.hudcompanion.ui.pages.linkWordOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.374 R1 on the API 36 emulator: the launcher icon with the wish on and no service starts the link within 5 s
 * (T1.383a, on the shell Home: the Hermes card "Stopped" -> "Connecting…" -> "Connected"); the wish off or a phone
 * that is not usable starts nothing; a
 * service stopped under a running app (the APK-update / kill case inside one instrumented process) comes back on the
 * next open; a returned network asks the running link for one attempt within 2 s, and nothing once the service
 * stopped. Screens are shot as base64 lines in logcat (prefix [SHOT_TAG]) for the task's evidence.
 */
class LinkStartOnOpenInstrumentedTest {
    /** The link port: `start()` waits for [gate] (so Home shows the not-started state first), retries are timed. */
    private class Link : ProtoLink {
        val status = MutableStateFlow(LinkStatus())
        val gate = CountDownLatch(1)
        val starts = AtomicInteger()
        val retries = CopyOnWriteArrayList<Long>()
        override val state: StateFlow<LinkStatus> = status
        override val messages: Flow<MsgOutBody> = emptyFlow()
        override val refusals: Flow<LaneRefusal> = emptyFlow()

        override fun start() {
            starts.incrementAndGet()
            gate.await(WAIT_S, TimeUnit.SECONDS)
            status.update { LinkStatus(started = true) }
        }

        override fun stop() = status.update { it.copy(connected = false, started = false) }

        override fun retryNow(): Boolean = retries.add(SystemClock.elapsedRealtime())

        override fun send(text: String): String? = null
    }

    private class Identity(
        private val enrolled: Boolean,
    ) : EnrolStarter {
        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = enrolled

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult = error("never enrols")
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val link = Link()
    private var screen: Activity? = null
    private val stopped = target.getString(R.string.app_home_link_stopped)
    private val connecting = target.getString(R.string.app_home_link_connecting)
    private val connected = target.getString(R.string.app_home_link_connected)
    private val off = target.getString(R.string.app_home_link_off)

    @Before
    fun setUp() {
        ScreenCapture.setAllowed(target, true) // evidence only: the screens apply FLAG_SECURE otherwise
        LinkServiceKit.stop()
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        ProtoProcess.install(ProtoController(link, ProtoGlasses({ FakeGlassesText() }, scope), dispatchers))
    }

    @After
    fun tearDown() {
        link.gate.countDown()
        screen?.let { open -> instrumentation.runOnMainSync { open.finish() } }
        LinkServiceKit.stop()
        shell("cmd connectivity airplane-mode disable")
        LinkWish(target).wanted = false
        EnrolStarter.testStarter = null
        ScreenCapture.setAllowed(target, false)
        ProtoProcess.install(null)
        scope.cancel()
    }

    @Test
    fun wishOnNoService_launcherStartsTheLinkWithinFiveSeconds() {
        EnrolStarter.testStarter = Identity(enrolled = true)
        LinkWish(target).wanted = true
        assertTrue("a service ran before the open", !serviceRunning())
        val opened = SystemClock.elapsedRealtime()
        val home = launch()
        waitUntil("the service runs", START_MS) { serviceRunning() && link.starts.get() == 1 }
        assertTrue("start took too long", SystemClock.elapsedRealtime() - opened <= START_MS)
        waitFor(home, stopped)
        shoot("open-1-stopped")
        link.gate.countDown()
        waitFor(home, connecting)
        shoot("open-2-reconnecting")
        link.status.value = LinkStatus(connected = true, started = true)
        waitFor(home, connected)
        shoot("open-3-up")
        assertTrue("the open wrote the wish", LinkWish(target).wanted)
    }

    @Test
    fun wishOff_openStartsNothing() {
        EnrolStarter.testStarter = Identity(enrolled = true)
        val home = launch()
        waitFor(home, off)
        Thread.sleep(QUIET_MS)
        assertTrue("a service started with the wish off", !serviceRunning())
        assertEquals("the link started", 0, link.starts.get())
        shoot("wish-off")
    }

    @Test
    fun notEnrolled_openStartsNothing() {
        EnrolStarter.testStarter = Identity(enrolled = false)
        LinkWish(target).wanted = true
        launch(viaLauncher = false)
        Thread.sleep(QUIET_MS)
        assertTrue("a service started for a phone that is not enrolled", !serviceRunning())
        assertEquals(0, link.starts.get())
    }

    @Test
    fun serviceGoneUnderTheApp_nextOpenBringsItBack() {
        EnrolStarter.testStarter = Identity(enrolled = true)
        link.gate.countDown()
        assertTrue(LinkService.startLink(target))
        waitUntil("the first link", START_MS) { link.status.value.started }
        target.stopService(Intent(target, LinkService::class.java)) // the kill / update stand-in: the wish stays on
        waitUntil("the service gone", START_MS) { !serviceRunning() && !link.status.value.started }
        val home = launch()
        waitUntil("the service back", START_MS) { serviceRunning() && link.status.value.started }
        waitFor(home, connecting)
        shoot("reopen-reconnecting")
    }

    @Test
    fun aReturnedNetworkAsksOnceWithinTwoSeconds_andNothingAfterStop() {
        link.gate.countDown()
        assertTrue(LinkService.startLink(target))
        waitUntil("the link started", START_MS) { link.status.value.started }
        Thread.sleep(FLOOR_PAST_MS) // the return comes long after any earlier ask, as at the 60 s backoff step
        val net = Watcher().also { it.register() }
        try {
            waitUntil("the watcher's own first report", NETWORK_MS) { net.availableAt.isNotEmpty() }
            val back = flap(net)
            val state = { "retries ${link.retries}, back $back, available ${net.availableAt}, lost ${net.lost}" }
            val end = SystemClock.elapsedRealtime() + RETURN_MS
            val asked = { link.retries.firstOrNull { it >= back - SLACK_MS } }
            while (asked() == null && SystemClock.elapsedRealtime() < end) Thread.sleep(POLL_MS)
            val delay = (asked() ?: Long.MAX_VALUE) - back
            assertTrue("no attempt within ${RETURN_MS}ms of the return: ${state()}", delay in -SLACK_MS..RETURN_MS)
            LinkServiceKit.stop()
            val before = link.retries.size
            flap(net)
            Thread.sleep(QUIET_MS)
            assertEquals("the callback outlived the service", before, link.retries.size)
        } finally {
            net.unregister()
        }
    }

    /** The test's own default-network callback: when the platform says the network went and came back. */
    private inner class Watcher : ConnectivityManager.NetworkCallback() {
        private val connectivity = target.getSystemService(ConnectivityManager::class.java)
        val availableAt = CopyOnWriteArrayList<Long>()
        val lost = AtomicInteger()

        fun register() = connectivity.registerDefaultNetworkCallback(this)

        fun unregister() = connectivity.unregisterNetworkCallback(this)

        override fun onAvailable(network: Network) {
            availableAt += SystemClock.elapsedRealtime()
        }

        override fun onLost(network: Network) {
            lost.incrementAndGet()
        }
    }

    /** Airplane mode on, then off; the time of the first network the platform reports back. */
    private fun flap(net: Watcher): Long {
        val lost = net.lost.get()
        val back = net.availableAt.size
        shell("cmd connectivity airplane-mode enable")
        waitUntil("the network lost", NETWORK_MS) { net.lost.get() > lost }
        shell("cmd connectivity airplane-mode disable")
        waitUntil("the network back", NETWORK_MS) { net.availableAt.size > back }
        return net.availableAt[back]
    }

    private fun launch(viaLauncher: Boolean = true): Activity {
        val monitor = instrumentation.addMonitor(ShellActivity::class.java.name, null, false)
        val intent =
            if (viaLauncher) {
                checkNotNull(target.packageManager.getLaunchIntentForPackage(target.packageName))
            } else {
                Intent(target, ShellActivity::class.java)
            }
        target.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val shown = instrumentation.waitForMonitorWithTimeout(monitor, START_MS)
        instrumentation.removeMonitor(monitor)
        return checkNotNull(shown) { "Home did not open" }.also { screen = it }
    }

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun serviceRunning(): Boolean =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .any { it.service.className == LinkService::class.java.name }

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).close()

    private fun waitUntil(
        what: String,
        limitMs: Long,
        condition: () -> Boolean,
    ) {
        val end = SystemClock.elapsedRealtime() + limitMs
        while (!condition() && SystemClock.elapsedRealtime() < end) Thread.sleep(POLL_MS)
        assertTrue("timed out: $what", condition())
    }

    /** Round 6 (T1.383a r2): Home shows no Hermes word; the word of the Hermes row Home is fed stands in for it. */
    private fun homeWord(activity: Activity): String {
        var word = ""
        instrumentation.runOnMainSync { word = target.getString(linkWordOf(HomeFeed.read(activity).link)) }
        return word
    }

    private fun waitFor(
        activity: Activity,
        word: String,
    ) = waitUntil("Home's link row reads $word: ${homeWord(activity)}", START_MS) { homeWord(activity) == word }

    /** The screen as base64 logcat lines, for the task's evidence (KB build-host-emulator-screenshots-via-logcat). */
    private fun shoot(name: String) {
        Thread.sleep(SETTLE_MS)
        val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "no screenshot" }
        val bytes = ByteArrayOutputStream().also { shot.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        val text = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        text.chunked(CHUNK).forEachIndexed { i, part -> println("$SHOT_TAG $name $i $part") }
        println("$SHOT_TAG $name end ${text.length}")
    }

    private companion object {
        const val SHOT_TAG = "T1374SHOT"
        const val CHUNK = 3000
        const val PNG_QUALITY = 100
        const val WAIT_S = 30L
        const val START_MS = 5_000L
        const val RETURN_MS = 2_000L
        const val FLOOR_PAST_MS = 6_000L
        const val SLACK_MS = 500L
        const val NETWORK_MS = 30_000L
        const val QUIET_MS = 3_000L
        const val POLL_MS = 50L
        const val SETTLE_MS = 1_000L
        const val MAX_SERVICES = 50
    }
}
