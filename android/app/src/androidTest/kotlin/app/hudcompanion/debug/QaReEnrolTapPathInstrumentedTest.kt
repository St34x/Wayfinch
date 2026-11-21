// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.debug.proto.ProtoController
import app.hudcompanion.debug.proto.ProtoDispatchers
import app.hudcompanion.debug.proto.ProtoGlasses
import app.hudcompanion.debug.proto.ProtoLink
import app.hudcompanion.debug.proto.ProtoProcess
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.enroll.EnrollActivity
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.service.NotificationPermissionRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * QA T1.376a, the way a user reaches it: Settings -> Link -> "Enrol this phone again" by REAL taps (`input tap` at the
 * button's screen position and on the dialog's accessibility nodes), RE-1 step 1 dialog, Cancel stays, Continue opens
 * the enrolment screen's paste input with the re-enrol title and notice. An enrolled phone is a test starter.
 */
class QaReEnrolTapPathInstrumentedTest {
    @get:Rule
    val notifications = NotificationPermissionRule()

    private class Link : ProtoLink {
        override val state: StateFlow<LinkStatus> = MutableStateFlow(LinkStatus())
        override val messages: Flow<MsgOutBody> = emptyFlow()
        override val refusals: Flow<LaneRefusal> = emptyFlow()

        override fun start() = Unit

        override fun stop() = Unit

        override fun send(text: String): String? = null
    }

    private class Enrolled : EnrolStarter {
        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = true

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult = error("no enrolment attempt in this test")
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val opened = mutableListOf<Activity>()
    private val monitors = mutableListOf<Instrumentation.ActivityMonitor>()

    @Before
    fun setUp() {
        EnrolStarter.testStarter = Enrolled()
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        ProtoProcess.install(ProtoController(Link(), ProtoGlasses({ FakeGlassesText() }, scope), dispatchers))
    }

    @After
    fun tearDown() {
        opened.forEach { instrumentation.runOnMainSync { it.finish() } }
        monitors.forEach { instrumentation.removeMonitor(it) }
        EnrolStarter.testStarter = null
        ProtoProcess.install(null)
        scope.cancel()
    }

    private fun tree(root: View): List<View> {
        val group = root as? ViewGroup ?: return listOf(root)
        return listOf(root) + (0 until group.childCount).flatMap { tree(group.getChildAt(it)) }
    }

    private fun views(activity: Activity): List<View> {
        var all = emptyList<View>()
        instrumentation.runOnMainSync { all = tree(activity.window.decorView) }
        return all
    }

    private fun waitUntil(
        what: String,
        check: () -> Boolean,
    ) {
        val end = System.currentTimeMillis() + WAIT_MS
        while (!check() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("timed out: $what", check())
    }

    private fun node(text: String): AccessibilityNodeInfo? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        return root.findAccessibilityNodeInfosByText(text).firstOrNull { it.text?.toString().equals(text, true) }
    }

    private fun tapNode(text: String) {
        waitUntil("node $text") { node(text) != null }
        val bounds = android.graphics.Rect()
        checkNotNull(node(text)).getBoundsInScreen(bounds)
        instrumentation.uiAutomation.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}").close()
    }

    /** A tap right after a window change can be lost on a loaded emulator: tap again (up to 3 times) until it shows. */
    private fun openDialog() {
        repeat(TAPS) {
            tapNode(ENTRY)
            val end = System.currentTimeMillis() + TAP_WAIT_MS
            while (node("Enrol again?") == null && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
            if (node("Enrol again?") != null) return
        }
        waitUntil("the step-1 dialog") { node("Enrol again?") != null }
    }

    private fun settings(): Activity {
        val intent = Intent(target, LinkSettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return instrumentation.startActivitySync(intent).also { opened += it }
    }

    @Test
    fun theEntryIsReachableByTapsCancelStaysAndContinueOpensTheReEnrolInput() {
        val enrol = instrumentation.addMonitor(EnrollActivity::class.java.name, null, false).also { monitors += it }
        val page = settings()
        waitUntil("the entry is visible") {
            views(page).filterIsInstance<Button>().any { it.text.toString() == ENTRY && it.visibility == View.VISIBLE }
        }
        // step 1: tap the entry -> the dialog, nothing else
        openDialog()
        assertNotNull("the dialog body", node(BODY))
        assertEquals("the dialog alone opens no enrolment screen", 0, enrol.hits)
        // Cancel stays on Settings
        tapNode("Cancel")
        waitUntil("the dialog is gone") { node("Enrol again?") == null }
        assertEquals(0, enrol.hits)
        assertTrue(views(page).filterIsInstance<TextView>().any { it.text.toString() == ENTRY })
        // step 1 again, Continue -> the paste input in re-enrol mode, opened by an intent without extras
        openDialog()
        tapNode("Continue")
        val screen = enrol.waitForActivityWithTimeout(WAIT_MS)
        assertNotNull("Continue did not open the enrolment screen", screen)
        opened += screen
        assertNull("the intent carries no payload", screen.intent.data)
        assertTrue("the intent carries no extra", screen.intent.extras?.isEmpty != false)
        waitUntil("the re-enrol title and notice") {
            val texts = views(screen).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }
            val shown = texts.map { it.text.toString() }
            "Enrol again" in shown && shown.any { "Your current enrolment stays until the new one finishes." in it }
        }
    }

    private companion object {
        const val ENTRY = "Enrol this phone again"
        const val BODY =
            "You'll need a new code from the root side. " +
                "This phone keeps its current enrolment and link until the new one finishes."
        const val WAIT_MS = 15_000L
        const val TAP_WAIT_MS = 6_000L
        const val TAPS = 3
        const val POLL_MS = 100L
    }
}
