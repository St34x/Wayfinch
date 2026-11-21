// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** QA T1.23k: what the screen rows of [EnrolEdgeLinksInstrumentedTest] and [EnrolLifecycleInstrumentedTest] share. */
internal object ScreenKit {
    const val WAIT_S = 20L
    const val SETTLE_MS = 1_500L
    const val CODE = "T123kScreenCodeAbCdEfG"
    private const val PIN_BYTES = 32
    private const val POLL_MS = 50L

    val target = InstrumentationRegistry.getInstrumentation().targetContext

    fun pin(byte: Int = 7): String =
        "sha256/" + Base64.getEncoder().encodeToString(ByteArray(PIN_BYTES) { byte.toByte() })

    /** A `wayfinch://enroll#…` link whose fragment is [json] (any text, well-formed or not). */
    fun fragment(json: String): String =
        "wayfinch://enroll#" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())

    fun json(
        url: String,
        pins: String = "\"${pin()}\"",
        extra: String = "",
    ): String = """{"version":1,"url":"$url","code":"$CODE","pins":[$pins]$extra}"""

    fun view(link: String?): Intent {
        val intent = Intent(target, EnrollActivity::class.java)
        intent.action = Intent.ACTION_VIEW
        if (link != null) intent.data = Uri.parse(link)
        return intent
    }

    fun <T> onScreen(
        screen: ActivityScenario<EnrollActivity>,
        read: (Activity) -> T,
    ): T {
        val out = AtomicReference<T>()
        screen.onActivity { out.set(read(it)) }
        return out.get()
    }

    fun views(root: View): List<View> {
        val children = if (root is ViewGroup) (0 until root.childCount).map { root.getChildAt(it) } else emptyList()
        return listOf(root) + children.flatMap { views(it) }
    }

    fun button(activity: Activity): Button? = views(activity.window.decorView).filterIsInstance<Button>().firstOrNull()

    /** The text of every visible `TextView` (the hidden message of the host state is not on the screen). */
    fun shown(screen: ActivityScenario<EnrollActivity>): List<String> =
        onScreen(screen) { a ->
            views(a.window.decorView)
                .filterIsInstance<TextView>()
                .filter { it.visibility == View.VISIBLE }
                .map { it.text.toString() }
        }

    fun enrolAt(host: String): String = target.getString(app.hudcompanion.R.string.app_enrol_at, host)

    fun awaitReady(screen: ActivityScenario<EnrollActivity>) =
        eventually("an enabled Enrol tap") {
            onScreen(screen) { a ->
                val enrol = button(a)
                enrol?.isEnabled == true && enrol.visibility == View.VISIBLE
            }
        }

    /** A real touch through `onTouchEvent`, as a finger: a disabled button does not click. */
    fun touch(screen: ActivityScenario<EnrollActivity>) =
        screen.onActivity { activity ->
            val button = button(activity) ?: return@onActivity
            val now = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(now, now, action, button.width / 2f, button.height / 2f, 0)
                button.dispatchTouchEvent(event)
                event.recycle()
            }
        }

    fun eventually(
        what: String,
        holds: () -> Boolean,
    ) {
        val end = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(WAIT_S)
        while (!holds()) {
            check(SystemClock.uptimeMillis() < end) { "never: $what" }
            Thread.sleep(POLL_MS)
        }
    }

    fun parsed(link: String): EnrolmentPayload.Parsed? = EnrolmentPayload.parse(link) as? EnrolmentPayload.Parsed
}

/** A starter that only records and blocks on latches; it never touches the network or the Keystore. */
internal class ScriptedStarter : EnrolStarter {
    @Volatile var checkGate = CountDownLatch(0)

    @Volatile var startGate = CountDownLatch(0)

    @Volatile var pendingThrows: RuntimeException? = null

    @Volatile var startThrows: RuntimeException? = null
    val checks = AtomicInteger()
    val started = CopyOnWriteArrayList<EnrolmentPayload.Parsed>()
    private val running = AtomicInteger()

    override fun startupCheck(): EnrolResult? {
        checks.incrementAndGet()
        check(checkGate.await(ScreenKit.WAIT_S, TimeUnit.SECONDS)) { "the check was never released" }
        return null
    }

    /** True while an attempt runs, as the marker on disk would say. */
    override fun inProgress(): Boolean {
        pendingThrows?.let { throw it }
        return running.get() > 0
    }

    override fun start(
        parsed: EnrolmentPayload.Parsed,
        keyShown: (String) -> Unit,
    ): EnrolResult {
        started += parsed
        running.incrementAndGet()
        try {
            startThrows?.let { throw it }
            check(startGate.await(ScreenKit.WAIT_S, TimeUnit.SECONDS)) { "the attempt was never released" }
        } finally {
            running.decrementAndGet()
        }
        return EnrolResult.Failed
    }
}
