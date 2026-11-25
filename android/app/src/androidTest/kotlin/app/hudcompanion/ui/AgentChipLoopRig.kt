// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.InsetDrawable
import android.os.SystemClock
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.conversation.ChatAgent
import app.hudcompanion.conversation.ChatFilter
import app.hudcompanion.conversation.ChatMessage
import app.hudcompanion.conversation.ChatOrigin
import app.hudcompanion.conversation.ChatState
import app.hudcompanion.conversation.ChatView
import app.hudcompanion.conversation.ConversationState
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.kit.all
import app.hudcompanion.shell.kit.KitAgentChip
import app.hudcompanion.shell.kit.KitField
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.ui.pages.AssistantFacts
import app.hudcompanion.ui.pages.AssistantHost
import app.hudcompanion.ui.pages.AssistantPage
import app.hudcompanion.ui.pages.AssistantScreen
import org.junit.Assert.assertEquals
import java.io.ByteArrayOutputStream

/**
 * The agent chip and its looping strip on the Assistant tab's real page over a fake owner: mounting a chat of given
 * agents, real touches in screen pixels (taps and drags, slow ones ending still so no fling follows), the strip's
 * drawn names, screen bounds, and a crop of the page bottom as PNG lines tagged `acl-shot` for the UI-5 sheet.
 */
internal class AgentChipLoopRig(
    val display: DisplayRig,
) {
    val shell = ShellRig(display)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** The tab's owner side, recording every send. */
    class Owner : AssistantHost {
        val sent = mutableListOf<Pair<String, ChatFilter>>()

        override fun send(
            text: String,
            to: ChatFilter,
        ): Boolean = sent.add(text to to)

        override fun showing(filter: ChatFilter?) = Unit

        override fun switched(
            lane: String,
            on: Boolean,
        ) = Unit

        override fun pickerClosed() = Unit
    }

    /** A mounted page: the screen, its owner and the activity. */
    class Mounted(
        val activity: ShellActivity,
        val screen: AssistantScreen,
        val owner: Owner,
    )

    /** The facts of a chat with [lanes] (the first is home) showing one question and its answer. */
    fun facts(lanes: List<String>): AssistantFacts {
        val lane = lanes.first()
        val messages =
            listOf(
                ChatMessage("q1", TIME, true, lane, null, ChatOrigin.TYPED, QUESTION, null, ChatState.SENT),
                ChatMessage("a1", TIME, false, lane, lane, ChatOrigin.TYPED, ANSWER, null, ChatState.SENT),
            )
        val agents = lanes.map { ChatAgent(it, it, writable = true, unread = 0) }
        val up = ConversationState(link = LinkStatus(connected = true))
        return AssistantFacts(ChatView(messages = messages, agents = agents, homeLane = lane), up, available = true)
    }

    /** Opens the Assistant tab at [viewport] and puts a page of [lanes] in its place; [forward] TalkBack steps on. */
    fun mount(
        lanes: List<String>,
        forward: Int = 0,
        viewport: Viewport = Viewport.REFERENCE,
    ): Mounted {
        val activity = shell.show(viewport)
        val owner = Owner()
        val into = shell.tapTab(activity, ASSISTANT).let { shell.onMain { shell.page(activity).parent.parent } }
        val screen =
            shell.onMain {
                val screen = AssistantPage.create(activity, KitStyle(activity), owner)
                screen.render(facts(lanes))
                (into as ViewGroup).removeAllViews()
                into.addView(screen.root, FrameLayout.LayoutParams(MATCH, MATCH))
                into.rootView.requestApplyInsets()
                screen
            }
        shell.settle()
        repeat(forward) { shell.onMain { chip(activity).performAccessibilityAction(SCROLL_FORWARD, null) } }
        shell.settle()
        return Mounted(activity, screen, owner)
    }

    /** A new page of [lanes] in the place of [page]'s, on the same activity; [forward] TalkBack steps on. */
    fun swap(
        page: Mounted,
        lanes: List<String>,
        forward: Int = 0,
    ): Mounted {
        val owner = Owner()
        val screen =
            shell.onMain {
                val into = page.screen.root.parent as ViewGroup
                val screen = AssistantPage.create(page.activity, KitStyle(page.activity), owner)
                screen.render(facts(lanes))
                into.removeAllViews()
                into.addView(screen.root, FrameLayout.LayoutParams(MATCH, MATCH))
                screen
            }
        shell.settle()
        repeat(forward) { shell.onMain { chip(page.activity).performAccessibilityAction(SCROLL_FORWARD, null) } }
        shell.settle()
        return Mounted(page.activity, screen, owner)
    }

    fun chip(activity: ShellActivity): KitAgentChip = content(activity).all<KitAgentChip>().single()

    fun field(activity: ShellActivity): KitField = content(activity).all<KitField>().single()

    /** Send, the last control inside the field (the mic left of it is not bound on this page). */
    fun send(activity: ShellActivity): View =
        shell.onMain { (checkNotNull(field(activity).trailing) as ViewGroup).let { it.getChildAt(it.childCount - 1) } }

    fun list(activity: ShellActivity): View = content(activity).all<PageFrame>().single().scroll

    private fun content(activity: ShellActivity): View = activity.findViewById(android.R.id.content)

    /** The names the open strip draws, left to right. */
    fun names(chip: KitAgentChip): List<String> = shell.onMain { chip.strip.all<TextView>().map { it.text.toString() } }

    /** The strip's centred name: the one on the highlight pill. */
    fun centred(chip: KitAgentChip): TextView =
        shell.onMain { chip.strip.all<TextView>().single { it.background != null } }

    /** [view]'s bounds in screen pixels. */
    fun bounds(view: View): Rect =
        shell.onMain {
            val at = IntArray(2).also(view::getLocationOnScreen)
            Rect(at[0], at[1], at[0] + view.width, at[1] + view.height)
        }

    /** The gaps from the open strip's glass pill to its name fill: left, top, right, bottom, in screen pixels. */
    fun fillGaps(chip: KitAgentChip): List<Int> {
        val inner = shell.onMain { (chip.strip.background as InsetDrawable).drawable?.bounds ?: Rect() }
        val strip = bounds(chip.strip)
        val fill = bounds(centred(chip))
        return listOf(
            fill.left - (strip.left + inner.left),
            fill.top - (strip.top + inner.top),
            strip.left + inner.right - fill.right,
            strip.top + inner.bottom - fill.bottom,
        )
    }

    /** Sets the system's animator duration scale ("0" = off) and waits until the platform reports it. */
    fun scale(value: String) {
        display.shell("settings put global animator_duration_scale $value")
        val wanted = value != "0"
        repeat(SCALE_POLLS) {
            if (shell.onMain { ValueAnimator.areAnimatorsEnabled() } != wanted) Thread.sleep(POLL_MS)
        }
        assertEquals(wanted, shell.onMain { ValueAnimator.areAnimatorsEnabled() })
    }

    /** A fast drag of one and a half names to the left across the open strip of [chip], lifted at once. */
    fun fling(chip: KitAgentChip) {
        val strip = bounds(chip.strip)
        val d = chip.resources.displayMetrics.density
        drag(strip.right - EDGE_DP * d to strip.exactCenterY(), -FLING_DP * d to 0f, FAST_GAP_MS, 0)
    }

    /** A real tap at [x], [y] screen pixels. */
    fun tap(
        x: Float,
        y: Float,
    ) {
        val down = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, down, x, y)
        send(MotionEvent.ACTION_UP, down, x, y)
        shell.settle()
    }

    fun tapMiddle(view: View) = bounds(view).let { tap(it.exactCenterX(), it.exactCenterY()) }

    /** A real drag from [x], [y] by [dx], [dy] px in [MOVES] moves [gapMs] apart; [stillMs] > 0 ends it still. */
    fun drag(
        from: Pair<Float, Float>,
        by: Pair<Float, Float>,
        gapMs: Long,
        stillMs: Long,
    ) {
        val (x, y) = from
        val down = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, down, x, y)
        for (i in 1..MOVES) {
            Thread.sleep(gapMs)
            send(MotionEvent.ACTION_MOVE, down, x + by.first * i / MOVES, y + by.second * i / MOVES)
        }
        if (stillMs > 0) {
            Thread.sleep(stillMs)
            send(MotionEvent.ACTION_MOVE, down, x + by.first, y + by.second)
        }
        send(MotionEvent.ACTION_UP, down, x + by.first, y + by.second)
        shell.settle()
    }

    /** A slow drag across the open strip of [chip] by [steps] names (positive: toward the next name). */
    fun turn(
        chip: KitAgentChip,
        steps: Int,
    ) {
        val strip = bounds(chip.strip)
        val d = chip.resources.displayMetrics.density
        val by = -(steps * STEP_DP + EXTRA_DP * Integer.signum(steps)) * d
        val x = if (steps > 0) strip.right - EDGE_DP * d else strip.left + EDGE_DP * d
        drag(x to strip.exactCenterY(), by to 0f, SLOW_GAP_MS, STILL_MS)
    }

    /** The bottom of [view] as drawn now, as PNG lines tagged with [state] (a crop: a full screen loses lines). */
    fun shot(
        view: View,
        state: String,
    ) = shell.onMain {
        val height = minOf(view.height, (SHOT_DP * view.resources.displayMetrics.density).toInt())
        val bitmap = Bitmap.createBitmap(view.width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(KitStyle(view.context).background)
        val canvas = Canvas(bitmap)
        canvas.translate(0f, (height - view.height).toFloat())
        view.draw(canvas)
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        val parts = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP).chunked(CHUNK)
        // stdout lands in logcat, as the composer's shots do (the platform logger is the app logger's only)
        parts.forEachIndexed { i, part -> println("$TAG: $state ${i + 1}/${parts.size} $part") }
    }

    private fun send(
        action: Int,
        down: Long,
        x: Float,
        y: Float,
    ) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        instrumentation.sendPointerSync(event)
        event.recycle()
    }

    private companion object {
        private const val TAG = "acl-shot"
        private const val ASSISTANT = 1
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val SCROLL_FORWARD = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        private const val MOVES = 10
        private const val SLOW_GAP_MS = 30L
        private const val STILL_MS = 300L
        private const val STEP_DP = 48f
        private const val EXTRA_DP = 8f
        private const val EDGE_DP = 24f
        private const val FLING_DP = 72f
        private const val FAST_GAP_MS = 4L
        private const val SCALE_POLLS = 20
        private const val POLL_MS = 250L
        private const val SHOT_DP = 260
        private const val CHUNK = 3000
        private const val PNG_QUALITY = 100
        private const val TIME = 1_763_300_000_000L
        private const val QUESTION = "Is build 412 green?"
        private const val ANSWER = "Yes, build 412 is green. Two tests were flaky and I re-ran them; both pass now."
    }
}
