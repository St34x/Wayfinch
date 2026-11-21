// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import android.app.Activity
import android.app.AlertDialog
import android.app.Instrumentation
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.enroll.EnrollActivity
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertTrue
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * The fixtures of [TryAgainBannerInstrumentedTest]: an enrolled phone (a starter that counts attempts), the link wish
 * on, the service running a controller over a fake link in a given state, Home open; view lookups, the PS-52 dialog of
 * the screen's banner, covered touches, the viewport (`wm size` / `wm density`) and screenshots as base64 logcat lines
 * (prefix [SHOT_TAG], halved above [MAX_SHOT_BYTES]).
 */
@Suppress("UnnecessaryAbstractClass") // reason: the fixtures of one instrumented class, apart for the size limit
abstract class TryAgainBannerRig {
    /** A link in a fixed state; it counts `tryAgain()`, `retryNow()` and `stop()`. */
    internal class Link(
        initial: LinkStatus,
    ) : ProtoLink {
        val status = MutableStateFlow(initial)
        override val state: StateFlow<LinkStatus> = status
        override val messages: Flow<MsgOutBody> = emptyFlow()
        override val refusals: Flow<LaneRefusal> = emptyFlow()
        val tries = AtomicInteger()
        val retries = AtomicInteger()
        val stops = AtomicInteger()
        val starts = AtomicInteger()

        override fun start() {
            starts.incrementAndGet()
        }

        override fun stop() {
            stops.incrementAndGet()
        }

        override fun tryAgain(): Boolean = tries.incrementAndGet() < 0

        override fun retryNow(): Boolean = retries.incrementAndGet() < 0

        override fun send(text: String): String? = null
    }

    /** An enrolled phone; [started] counts enrolment attempts (none may start in these rows). */
    internal class Enrolled : EnrolStarter {
        val started = AtomicInteger()

        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = true

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult {
            started.incrementAndGet()
            error("no enrolment attempt in this test")
        }
    }

    internal val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
    internal val target = instrumentation.targetContext
    internal val density = target.resources.displayMetrics.density
    internal val starter = Enrolled()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val opened = mutableListOf<Activity>()
    internal lateinit var controller: ProtoController

    fun setUpRig() {
        ScreenCapture.setAllowed(target, true) // evidence only: the screens apply FLAG_SECURE otherwise
        EnrolStarter.testStarter = starter
    }

    fun tearDownRig() {
        opened.forEach { open -> instrumentation.runOnMainSync { open.finish() } }
        LinkServiceKit.stop()
        EnrolStarter.testStarter = null
        LinkWish(target).wanted = false
        ScreenCapture.setAllowed(target, false)
        ProtoProcess.install(null)
        shell("wm size reset")
        shell("wm density reset")
        scope.cancel()
    }

    internal fun home(link: Link): PrototypeActivity {
        LinkWish(target).wanted = true
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        controller = ProtoController(link, ProtoGlasses({ FakeGlassesText() }, scope), dispatchers)
        ProtoProcess.install(controller)
        assertTrue("the platform refused the link start", LinkService.startLink(target))
        waitUntil("the service started the link") { link.starts.get() == 1 && running() }
        Thread.sleep(SETTLE_MS) // the controller keeps the started link right after `start()` returned
        val intent = Intent(target, PrototypeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return (instrumentation.startActivitySync(intent) as PrototypeActivity).also { opened += it }
    }

    internal fun keep(activity: Activity) {
        opened += activity
    }

    private fun running(): Boolean {
        var on = false
        instrumentation.runOnMainSync { on = LinkService.linkRunning }
        return on
    }

    /** The screen's banner (a private field of the activity: read by reflection, no seam in the screen). */
    internal fun banner(activity: PrototypeActivity): HomeBanner =
        PrototypeActivity::class.java
            .getDeclaredField("banner")
            .apply { isAccessible = true }
            .get(activity) as HomeBanner

    internal fun openDialog(activity: PrototypeActivity): AlertDialog {
        instrumentation.runOnMainSync { banner(activity).card.enrolAgain.performClick() }
        waitUntil("PS-52 shows") { banner(activity).dialog?.isShowing == true }
        return checkNotNull(banner(activity).dialog)
    }

    internal fun button(
        dialog: AlertDialog,
        which: Int,
    ): View = checkNotNull(dialog.getButton(which))

    internal val continueButton = DialogInterface.BUTTON_POSITIVE
    internal val cancelButton = DialogInterface.BUTTON_NEGATIVE

    internal fun views(root: View): List<View> {
        val all = mutableListOf<View>()

        fun walk(view: View) {
            all += view
            if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it)) }
        }
        instrumentation.runOnMainSync { walk(root) }
        return all
    }

    /** The texts the user sees (shown views only). */
    internal fun shownTexts(root: View): List<String> {
        val views = views(root)
        val texts = mutableListOf<String>()
        instrumentation.runOnMainSync {
            views.filter { it is TextView && it.isShown }.forEach { texts += (it as TextView).text.toString() }
        }
        return texts
    }

    internal fun reEnrolInput(screen: Activity): Boolean {
        val all = views(screen.window.decorView)
        val title = target.getString(app.hudcompanion.R.string.app_reenrol_title)
        var ok = false
        instrumentation.runOnMainSync {
            ok = all.any { it is TextView && it !is EditText && it.isShown && it.text.toString() == title } &&
                all.any { it is EditText && it.isShown }
        }
        return ok
    }

    internal fun touch(
        view: View,
        flag: Int,
    ) = instrumentation.runOnMainSync {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0 })
            val point = MotionEvent.PointerCoords()
            point.x = view.width / 2f
            point.y = view.height / 2f
            val event = MotionEvent.obtain(now, now, action, 1, props, arrayOf(point), 0, 0, 1f, 1f, 0, 0, 0, flag)
            view.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    internal fun waitUntil(
        what: String,
        budgetMs: Long = WAIT_MS,
        check: () -> Boolean,
    ) {
        val end = System.currentTimeMillis() + budgetMs
        while (!check() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("timed out: $what", check())
    }

    internal fun shell(command: String): String =
        ParcelFileDescriptor
            .AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader()
            .use { it.readText() }

    /** The emulator's viewport in dp at density 2 (320 dpi): 412x915 or 360x640, before Home opens. */
    internal fun viewport(
        widthDp: Int,
        heightDp: Int,
    ) {
        shell("wm density $DPI")
        shell("wm size ${widthDp * 2}x${heightDp * 2}")
        Thread.sleep(SETTLE_MS)
    }

    /** The screen as a PNG in base64 logcat lines, halved when the PNG is over [MAX_SHOT_BYTES] (logcat cuts it). */
    internal fun shoot(name: String) {
        Thread.sleep(SETTLE_MS)
        val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "no screenshot" }
        var bytes = ByteArrayOutputStream().also { shot.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        if (bytes.size() > MAX_SHOT_BYTES) {
            val half = Bitmap.createScaledBitmap(shot, shot.width / 2, shot.height / 2, true)
            bytes = ByteArrayOutputStream().also { half.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        }
        val text = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        text.chunked(CHUNK).forEachIndexed { i, part -> println("$SHOT_TAG $name $i $part") }
        println("$SHOT_TAG $name end ${text.length}")
    }

    companion object {
        const val SHOT_TAG = "T1376BSHOT"
        const val CHUNK = 3000
        const val PNG_QUALITY = 100
        const val MAX_SHOT_BYTES = 150_000
        const val DPI = 320
        const val WAIT_MS = 10_000L
        const val POLL_MS = 100L
        const val SETTLE_MS = 1_500L
    }
}
