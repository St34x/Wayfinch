// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import android.content.Intent
import android.text.Spanned
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.MsgOutKind
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.LinkServiceKit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T1.245 on a device: SAT-PL-A6 (literal text, nothing clickable), A7 (FLAG_SECURE, no text in the log), A10. */
class PrototypeScreenInstrumentedTest {
    private class Link : ProtoLink {
        val status = MutableStateFlow(LinkStatus(connected = true))
        val inbound = Channel<MsgOutBody>(Channel.UNLIMITED)
        val sent = mutableListOf<String>()
        override val state: StateFlow<LinkStatus> = status
        override val messages: Flow<MsgOutBody> = inbound.receiveAsFlow()
        override val refusals: Flow<LaneRefusal> = Channel<LaneRefusal>().receiveAsFlow()

        override fun start() = Unit

        override fun stop() = Unit

        override fun send(text: String): String? = "id".also { sent += text }
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val link = Link()
    private val glasses = FakeGlassesText()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)

    @After
    fun tearDown() {
        LinkServiceKit.stop()
        ProtoProcess.install(null)
        scope.cancel()
    }

    private fun open(): PrototypeActivity {
        glasses.setState(GlassesTextState.CONNECTED)
        ProtoProcess.install(
            ProtoController(link, ProtoGlasses({ glasses }, scope), dispatchers).also { it.replyPage = { true } },
        )
        LinkService.startLink(target) // the screen has no link control (T1.345)
        val intent = Intent(target, PrototypeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return instrumentation.startActivitySync(intent) as PrototypeActivity
    }

    private fun views(root: View): List<View> {
        val group = root as? ViewGroup ?: return listOf(root)
        return listOf(root) + (0 until group.childCount).flatMap { views(group.getChildAt(it)) }
    }

    private fun shownAnswer(
        activity: PrototypeActivity,
        text: String,
    ): TextView? {
        var found: TextView? = null
        repeat(WAIT_TRIES) {
            instrumentation.runOnMainSync {
                val texts = views(activity.window.decorView).filterIsInstance<TextView>()
                found = texts.firstOrNull { it.text.toString() == text }
            }
            if (found != null) return found
            Thread.sleep(POLL_MS)
        }
        return null
    }

    private fun answer(text: String) {
        link.inbound.trySend(MsgOutBody(MsgOutKind.ANSWER, text, "chat", true))
    }

    /** The glasses adapter is built on the first "Connect glasses"; answers are drawn only after it. */
    private fun connectGlasses() {
        ProtoProcess.controller(target).connectGlasses()
        repeat(WAIT_TRIES) {
            if (glasses.calls.none { it.kind == FakeGlassesText.Kind.CONNECT }) Thread.sleep(POLL_MS)
        }
        assertTrue("connect reached the adapter", glasses.calls.any { it.kind == FakeGlassesText.Kind.CONNECT })
    }

    @Test
    fun answersWithLinksAreShownAsLiteralTextAndNothingIsClickable() {
        val activity = open()
        connectGlasses()
        val texts =
            listOf(
                "https://example.org/a?b=c",
                "intent://scan/#Intent;scheme=zxing;end",
                "<a href=\"https://example.org\">click</a>",
                "[click](https://example.org) and **bold**",
                "tel:+15550100 mail@example.org 12 Main Street",
            )
        try {
            texts.forEach { text ->
                answer(text)
                val view = shownAnswer(activity, text)
                assertNotNull("the literal text is shown: $text", view)
                instrumentation.runOnMainSync {
                    val shown = checkNotNull(view)
                    assertEquals(0, shown.autoLinkMask)
                    assertTrue("no movement method that follows links", shown.movementMethod == null)
                    assertEquals(0, shown.urls.size)
                    val spans = (shown.text as? Spanned)?.getSpans(0, shown.text.length, Any::class.java).orEmpty()
                    assertTrue("a link span on $text", spans.none { it is URLSpan || it is ClickableSpan })
                    assertFalse("clickable", shown.isClickable)
                }
            }
            assertEquals(texts.size, glasses.calls.count { it.kind == FakeGlassesText.Kind.SHOW_TEXT })
            assertEquals(texts, glasses.calls.filter { it.text != null }.map { it.text })
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun theWindowIsSecureAndTheLogHoldsNoMessageText() {
        val planted = listOf("planted", "answer", "text", "7f3a").joinToString("-")
        val activity = open()
        try {
            answer(planted)
            assertNotNull(shownAnswer(activity, planted))
            var flags = 0
            instrumentation.runOnMainSync { flags = activity.window.attributes.flags }
            assertTrue("FLAG_SECURE", flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            val log =
                Runtime
                    .getRuntime()
                    .exec(arrayOf("logcat", "-d"))
                    .inputStream
                    .bufferedReader()
                    .readText()
            assertFalse("message text in the log", planted in log)
            assertNull(ProtoGlassesLog.recent().firstOrNull { planted in it })
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun typedTextLeavesAsOneMessageAndAnAnswerIsOneSetText() {
        val activity = open()
        connectGlasses()
        try {
            val controller = ProtoProcess.controller(target)
            repeat(WAIT_TRIES) { if (!controller.canSend("typed question")) Thread.sleep(POLL_MS) }
            assertTrue(controller.send("typed question"))
            assertEquals(listOf("typed question"), link.sent)
            answer("the answer")
            assertNotNull(shownAnswer(activity, "the answer"))
            assertEquals(listOf("the answer"), glasses.calls.filter { it.text != null }.map { it.text })
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    /** T1.349: 60 answers are all plain rows (no count limit), scrolled to the newest. */
    @Test
    fun historyKeepsEveryRowAndScrollsToTheNewest() {
        val activity = open()
        try {
            // what fitSystemBars() does on a phone: status bar on top, navigation bar and keyboard below
            instrumentation.runOnMainSync {
                val scroll = views(activity.window.decorView).filterIsInstance<ScrollView>().first()
                scroll.setPadding(scroll.paddingLeft, SYSTEM_TOP_PX, scroll.paddingRight, KEYBOARD_BOTTOM_PX)
            }
            (1..60).forEach { answer("msg-%02d".format(it)) }
            assertNotNull(shownAnswer(activity, "msg-60"))
            instrumentation.waitForIdleSync()
            val rows = rows(activity)
            assertEquals((1..60).map { "msg-%02d".format(it) }, rows.map { it.text.toString() })
            assertTrue("the oldest row is kept", rows.any { it.text.toString() == "msg-01" })
            instrumentation.runOnMainSync {
                val scroll = views(activity.window.decorView).filterIsInstance<ScrollView>().first()
                assertTrue("older rows are above", scroll.canScrollVertically(-1))
                val shown = IntArray(2).also { scroll.getLocationOnScreen(it) }[1]
                val row = IntArray(2).also { rows.last().getLocationOnScreen(it) }[1]
                val top = shown + scroll.paddingTop
                val bottom = shown + scroll.height - scroll.paddingBottom
                assertTrue("the newest row starts inside the viewport ($row, $top..$bottom)", row >= top)
                assertTrue(
                    "the newest row ends inside the viewport (${row + rows.last().height}, $top..$bottom)",
                    row + rows.last().height <= bottom,
                )
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    /** T1.349: the controller outlives the activity, so a recreated screen draws the same list, newest last. */
    @Test
    fun historySurvivesARecreate() {
        val activity = open()
        try {
            val controller = ProtoProcess.controller(target)
            repeat(WAIT_TRIES) { if (!controller.canSend("kept question")) Thread.sleep(POLL_MS) }
            assertTrue(controller.send("kept question"))
            answer("kept answer")
            assertNotNull(shownAnswer(activity, "kept answer"))
            instrumentation.runOnMainSync { activity.recreate() }
            var fresh: PrototypeActivity? = null
            repeat(WAIT_TRIES) {
                instrumentation.runOnMainSync {
                    val resumed = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    fresh = resumed.filterIsInstance<PrototypeActivity>().firstOrNull { it !== activity }
                }
                if (fresh == null) Thread.sleep(POLL_MS)
            }
            val again = checkNotNull(fresh) { "no recreated screen" }
            assertNotNull(shownAnswer(again, "kept answer"))
            assertEquals(listOf("kept question", "kept answer"), rows(again).map { it.text.toString() })
            instrumentation.runOnMainSync { again.finish() }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun rows(activity: PrototypeActivity): List<TextView> {
        var found = emptyList<TextView>()
        instrumentation.runOnMainSync {
            val columns = views(activity.window.decorView).filterIsInstance<LinearLayout>()
            val history = columns.firstOrNull { it.isHistory() }
            found = history?.let { h -> (0 until h.childCount).map { h.getChildAt(it) as TextView } }.orEmpty()
        }
        return found
    }

    /** The history column is the one whose children are all plain rows (the screen's own column holds buttons). */
    private fun LinearLayout.isHistory(): Boolean {
        val kids = (0 until childCount).map { getChildAt(it) }
        return kids.isNotEmpty() && kids.all { it is TextView && it !is Button }
    }

    private companion object {
        const val WAIT_TRIES = 100
        const val POLL_MS = 50L
        const val SYSTEM_TOP_PX = 120
        const val KEYBOARD_BOTTOM_PX = 700
    }
}
