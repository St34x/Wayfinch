// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import android.content.Intent
import android.graphics.Bitmap
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.tls.RefuseReason
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.LinkServiceKit
import app.hudcompanion.service.LinkWish
import app.hudcompanion.shell.ScreenCapture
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * T1.375 R2-4 on the emulator (rule L6): with the wish on, Home says "Link: stopped" once the service is gone (stopped
 * through the platform's `stopService`, the wish kept), never "Link: reconnecting"; a refused plan says "Link: down".
 * The fake link keeps `started` as `HermesLink` does (true from `start()` to `stop()`). Each state is captured as a
 * screenshot under the app's external files dir `additional_test_output/` and as base64 lines in logcat
 * (`System.out`, prefix [SHOT_TAG]).
 */
class LinkWordScreenInstrumentedTest {
    private class Link(
        private val onStart: LinkStatus,
    ) : ProtoLink {
        val status = MutableStateFlow(LinkStatus())
        override val state: StateFlow<LinkStatus> = status
        override val messages: Flow<MsgOutBody> = emptyFlow()
        override val refusals: Flow<LaneRefusal> = emptyFlow()

        override fun start() = status.update { onStart }

        override fun stop() = status.update { it.copy(connected = false, started = false) }

        override fun send(text: String): String? = null
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
    private var screen: PrototypeActivity? = null

    @Before
    fun setUp() {
        ScreenCapture.setAllowed(target, true) // evidence only: the screens apply FLAG_SECURE otherwise
    }

    @After
    fun tearDown() {
        screen?.let { open -> instrumentation.runOnMainSync { open.finish() } }
        LinkServiceKit.stop()
        LinkWish(target).wanted = false
        ScreenCapture.setAllowed(target, false)
        ProtoProcess.install(null)
        scope.cancel()
    }

    private fun home(link: Link): PrototypeActivity {
        ProtoProcess.install(ProtoController(link, ProtoGlasses({ FakeGlassesText() }, scope), dispatchers))
        assertTrue("the platform refused the link start", LinkService.startLink(target))
        val intent = Intent(target, PrototypeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return (instrumentation.startActivitySync(intent) as PrototypeActivity).also { screen = it }
    }

    private fun words(activity: PrototypeActivity): List<String> {
        val all = mutableListOf<String>()

        fun walk(view: View) {
            if (view is TextView) all += view.text.toString()
            if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it)) }
        }
        instrumentation.runOnMainSync { walk(activity.window.decorView) }
        return all
    }

    private fun waitFor(
        activity: PrototypeActivity,
        word: String,
    ) {
        val end = System.currentTimeMillis() + WAIT_MS
        while (word !in words(activity) && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("Home does not read $word: ${words(activity)}", word in words(activity))
    }

    @Test
    fun theWishOnAndTheServiceStopped_readsLinkStopped_neverReconnecting() {
        val link = Link(LinkStatus(started = true))
        val activity = home(link)
        waitFor(activity, RECONNECTING) // the service runs the link: it retries by itself
        target.stopService(Intent(target, LinkService::class.java)) // the test hook: the wish stays on
        waitFor(activity, STOPPED)
        assertTrue("the wish was cleared", LinkWish(target).wanted)
        assertTrue("still reconnecting: ${words(activity)}", RECONNECTING !in words(activity))
        shoot("link-stopped")
    }

    @Test
    fun aRefusedPlan_readsLinkDown_neverReconnecting() {
        val activity = home(Link(LinkStatus(refused = RefuseReason.NO_IDENTITY, started = true)))
        waitFor(activity, DOWN)
        assertTrue("reconnecting: ${words(activity)}", RECONNECTING !in words(activity))
        shoot("link-down")
    }

    /** The screen as a PNG file in the external files dir and as base64 logcat lines, for the task's evidence. */
    private fun shoot(name: String) {
        Thread.sleep(SETTLE_MS)
        val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "no screenshot" }
        val bytes = ByteArrayOutputStream().also { shot.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        val dir = File(target.getExternalFilesDir(null), "additional_test_output").apply { mkdirs() }
        File(dir, "$name.png").writeBytes(bytes.toByteArray())
        val text = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        text.chunked(CHUNK).forEachIndexed { i, part -> println("$SHOT_TAG $name $i $part") }
        println("$SHOT_TAG $name end ${text.length}")
    }

    private companion object {
        const val RECONNECTING = "Link: reconnecting"
        const val STOPPED = "Link: stopped"
        const val DOWN = "Link: down"
        const val SHOT_TAG = "T1375SHOT"
        const val CHUNK = 3000
        const val PNG_QUALITY = 100
        const val WAIT_MS = 10_000L
        const val POLL_MS = 100L
        const val SETTLE_MS = 1_000L
    }
}
