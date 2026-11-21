// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.ScrollView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.KitAngleFan
import app.hudcompanion.shell.kit.KitStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import app.hudcompanion.uitokens.generated.Color as TokenColor

/**
 * The angle fan on the debug settings gallery (DS-FAN): its size at both viewports, what it paints (the zone, the
 * handle, in both themes), the drag with real touch events (the handle only, whole degrees, clamped, throttled, the
 * page not scrolling under it, a touch elsewhere scrolling the page) and TalkBack through the accessibility service
 * (one SeekBar, 5 degree steps, set progress, announced state, disabled). The fan's anatomy is the design's
 * (settings-subpages section 4): pivot 52 dp from the box's left, radius = width - 52 - 56, the far edge's value above
 * it, so the expected points are computed here from those numbers and not read from the kit.
 */
class KitAngleFanInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display, GALLERY)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val nightBefore = display.shell("cmd uimode night").trim()

    /** One fan on screen with what the test saw it report. */
    private inner class Shown(
        val activity: Activity,
        val fan: KitAngleFan,
    ) {
        val moved = mutableListOf<Int>()
        val sent = mutableListOf<Int>()
        val density = activity.resources.displayMetrics.density

        // the design's anatomy in dp from the fan's top-left corner (font scale 100 %: the title line is 28 dp)
        val radius = fan.width / density - PIVOT_DP - ROOM_DP
        val pivotY = (radius + VALUE_OUT_DP) * sin(Math.toRadians(FAR.toDouble())).toFloat() + TITLE_LINE_DP / 2 + 2f

        init {
            instrumentation.runOnMainSync {
                fan.onMove = { moved += it }
                fan.onSend = { sent += it }
                fan.requestRectangleOnScreen(Rect(0, 0, fan.width, fan.height), true)
            }
            Thread.sleep(SETTLE_MS)
        }

        /** The screen position in px of the point at [r] dp from the pivot on the ray of [degrees]. */
        fun at(
            r: Float,
            degrees: Float,
        ): Pair<Float, Float> {
            val on = IntArray(2).also { fan.getLocationOnScreen(it) }
            val rad = Math.toRadians(degrees.toDouble())
            return (on[0] + (PIVOT_DP + r * cos(rad).toFloat()) * density) to
                (on[1] + (pivotY - r * sin(rad).toFloat()) * density)
        }

        val angle: Int get() = onMain { fan.angle }

        /** A touch: down at [from], a move to each of [via], up at the last one; [gapMs] between the events. */
        fun touch(
            from: Pair<Float, Float>,
            via: List<Pair<Float, Float>>,
            gapMs: Long = GAP_MS,
        ) {
            val down = SystemClock.uptimeMillis()
            send(MotionEvent.ACTION_DOWN, down, down, from)
            via.forEachIndexed { i, p ->
                send(MotionEvent.ACTION_MOVE, down, down + gapMs * (i + 1), p)
                Thread.sleep(gapMs)
            }
            send(MotionEvent.ACTION_UP, down, down + gapMs * (via.size + 1), via.lastOrNull() ?: from)
            Thread.sleep(SETTLE_MS)
        }

        fun send(
            action: Int,
            downTime: Long,
            time: Long,
            at: Pair<Float, Float>,
        ) = instrumentation.sendPointerSync(MotionEvent.obtain(downTime, time, action, at.first, at.second, 0))

        /** The view as a bitmap: what its onDraw paints, no card behind it. */
        fun paint(): Bitmap {
            val bitmap = Bitmap.createBitmap(fan.width, fan.height, Bitmap.Config.ARGB_8888)
            instrumentation.runOnMainSync { fan.draw(Canvas(bitmap)) }
            return bitmap
        }

        /** The painted colour at [r] dp from the pivot on the ray of [degrees], then [dxDp] to the right. */
        fun pixel(
            bitmap: Bitmap,
            r: Float,
            degrees: Float,
            dxDp: Float = 0f,
        ): Int {
            val rad = Math.toRadians(degrees.toDouble())
            val x = ((PIVOT_DP + r * cos(rad).toFloat() + dxDp) * density).toInt()
            val y = ((pivotY - r * sin(rad).toFloat()) * density).toInt()
            return bitmap.getPixel(x, y)
        }

        fun <T> onMain(block: () -> T): T {
            var result: T? = null
            instrumentation.runOnMainSync { result = block() }
            @Suppress("UNCHECKED_CAST") // reason: result is set by block() on the main thread before the cast
            return result as T
        }
    }

    private fun show(
        index: Int = 0,
        viewport: Viewport = Viewport.REFERENCE,
    ): Shown {
        val activity = rig.show(viewport)
        val fans = activity.findViewById<android.view.View>(android.R.id.content).all<KitAngleFan>()
        return Shown(activity, fans[index])
    }

    private fun shot(dark: Boolean) {
        display.shell("cmd uimode night ${if (dark) "yes" else "no"}")
        try {
            Thread.sleep(NIGHT_MS)
            val shown = show()
            // the contact sheet: the fan in its card on the page, T1380SHOT lines in logcat (README of build-host)
            val name = "kit-angle-fan-${if (dark) "dark" else "light"}"
            ScreenConformance().inspect(shown.activity, name, Viewport.REFERENCE, logcat = true)
        } finally {
            display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
        }
    }

    @Test
    fun screenshotAt412x915Font100Light() = shot(dark = false)

    @Test
    fun screenshotAt412x915Font100Dark() = shot(dark = true)

    private fun scrollOf(shown: Shown): ScrollView =
        shown.activity
            .findViewById<android.view.View>(android.R.id.content)
            .all<ScrollView>()
            .first()

    private fun node(shown: Shown): AccessibilityNodeInfo {
        val root = checkNotNull(instrumentation.uiAutomation.rootInActiveWindow) { "no window in front" }
        val want = IntArray(2).also { shown.fan.getLocationOnScreen(it) }
        // walk the whole tree: the fan's node is the SeekBar nearest to the view's place (a clipped edge moves it)
        val seekBars = mutableListOf<AccessibilityNodeInfo>()
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.className?.toString() == "android.widget.SeekBar") seekBars += n
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.addLast(it) }
        }
        return checkNotNull(
            seekBars.minByOrNull { n ->
                Rect().also { n.getBoundsInScreen(it) }.let { abs(it.left - want[0]) + abs(it.top - want[1]) }
            },
        ) { "no SeekBar node in the tree under ${root.childCount} children; view at ${want.toList()}" }
    }

    private fun progress(value: Int): Bundle =
        Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value.toFloat()) }

    @Test
    fun theFanIsTheCardsInnerWidthAndAboutTwoHundredEightyFiveDpHighAt412() {
        val box = show().fan.boundsDp()
        assertEquals("fan width", 348f, box.width(), 0.6f)
        assertEquals("fan height", 285f, box.height(), 1.5f)
    }

    @Test
    fun theFanFitsAt360WithAShorterRadius() {
        val box = show(viewport = Viewport.SMALL).fan.boundsDp()
        assertEquals("fan width", 296f, box.width(), 0.6f)
        assertEquals("fan height", 240f, box.height(), 1.5f)
    }

    @Test
    fun aLargerFontKeepsTheValueInsideTheBox() {
        val shown = show(viewport = Viewport.REFERENCE_200)
        assertEquals("fan width", 348f, shown.fan.boundsDp().width(), 0.6f)
        val bitmap = shown.paint()
        val edge = (0 until bitmap.height).any { y -> (bitmap.getPixel(bitmap.width - 1, y) ushr ALPHA_SHIFT) != 0 }
        assertFalse("something is painted on the box's last pixel column", edge)
    }

    @Test
    fun theZoneFromTheAngleToTheFarEdgeIsTheYellowAttentionInTheLightTheme() {
        val shown = show()
        val bitmap = shown.paint()
        val r = shown.radius * ZONE_AT
        assertEquals("in the zone, 40 degrees", TokenColor.Phone.ATTENTION.toInt(), shown.pixel(bitmap, r, 40f))
        assertEquals("below the angle, 5 degrees", 0, shown.pixel(bitmap, r, 5f))
    }

    @Test
    fun theZoneIsGreyInTheDarkTheme() {
        display.shell("cmd uimode night yes")
        try {
            Thread.sleep(NIGHT_MS)
            val shown = show()
            val bitmap = shown.paint()
            val zone = shown.pixel(bitmap, shown.radius * ZONE_AT, 40f)
            assertEquals("grey zone", TokenColor.PhoneDark.SURFACE_VARIANT.toInt(), zone)
            assertNotEquals("not the light yellow", TokenColor.Phone.ATTENTION.toInt(), zone)
        } finally {
            display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
        }
    }

    @Test
    fun aDragOnTheHandleMovesItInWholeDegreesAndSendsTheFinalOne() {
        val shown = show()
        val from = shown.at(shown.radius, 15f)
        val path = listOf(20f, 25f, 30f, 33.4f).map { shown.at(shown.radius * DRAG_AT, it) }
        shown.touch(from, path)
        assertEquals("33.4 degrees rounds to 33", 33, shown.angle)
        assertEquals("the last move", 33, shown.moved.last())
        assertEquals("sorted: the handle only went up", shown.moved.sorted(), shown.moved)
        assertEquals("the final angle is sent", 33, shown.sent.last())
        assertTrue("at most one send per 300 ms plus the final: ${shown.sent}", shown.sent.size <= 3)
    }

    @Test
    fun theHandleFillIsSurfaceVariantWhileDraggingAndSurfaceAtRest() {
        val shown = show()
        val style = KitStyle(shown.activity)
        val rest = shown.paint()
        val handle = 15f
        assertEquals("at rest", style.surface, shown.pixel(rest, shown.radius, handle, dxDp = -HANDLE_FILL_DP))
        val down = SystemClock.uptimeMillis()
        val from = shown.at(shown.radius, handle)
        shown.send(MotionEvent.ACTION_DOWN, down, down, from)
        try {
            val dragging = shown.paint()
            val fill = shown.pixel(dragging, shown.radius, handle, dxDp = -HANDLE_FILL_DP)
            assertEquals("while dragging", style.surfaceVariant, fill)
        } finally {
            shown.send(MotionEvent.ACTION_UP, down, down + GAP_MS, from)
        }
        assertEquals("a touch that never moved changes nothing", 15, shown.angle)
        assertTrue("and sends nothing", shown.sent.isEmpty())
    }

    @Test
    fun theAngleIsClampedToTheRange() {
        val shown = show()
        val from = shown.at(shown.radius, 15f)
        shown.touch(from, listOf(shown.at(shown.radius, 85f)))
        assertEquals("steeper than the far edge", 60, shown.angle)
        shown.touch(shown.at(shown.radius, 60f), listOf(shown.at(shown.radius, -30f)))
        assertEquals("below the 0 degree line", 0, shown.angle)
        assertEquals(listOf(60, 0), shown.sent)
    }

    @Test
    fun aTouchOffTheHandleNeverMovesItAndScrollsThePage() {
        val shown = show()
        val scroll = scrollOf(shown)
        val before = shown.onMain { scroll.scrollY }
        val on = shown.at(shown.radius * ZONE_AT, 40f)
        shown.touch(on, listOf(on.first to on.second - SWIPE_PX / 2, on.first to on.second - SWIPE_PX))
        assertEquals("the handle stayed", 15, shown.angle)
        assertTrue("nothing was moved or sent", shown.moved.isEmpty() && shown.sent.isEmpty())
        assertTrue("the page scrolled instead", shown.onMain { scroll.scrollY } > before)
    }

    @Test
    fun aDragOnTheHandleKeepsThePageStill() {
        val shown = show()
        val scroll = scrollOf(shown)
        val before = shown.onMain { scroll.scrollY }
        val from = shown.at(shown.radius, 15f)
        shown.touch(from, listOf(from.first to from.second - SWIPE_PX / 2, from.first to from.second - SWIPE_PX))
        assertEquals("the page did not scroll", before, shown.onMain { scroll.scrollY })
        assertTrue("the handle moved", shown.angle > 15)
    }

    @Test
    fun aDisabledFanIsDrawnAt38PercentAndTakesNoDrag() {
        val shown = show(index = 1)
        assertFalse(shown.onMain { shown.fan.isEnabled })
        assertEquals(0.38f, shown.onMain { shown.fan.alpha }, 0.001f)
        shown.touch(shown.at(shown.radius, 15f), listOf(shown.at(shown.radius, 40f)))
        assertEquals(15, shown.angle)
        assertTrue(shown.moved.isEmpty() && shown.sent.isEmpty())
    }

    @Test
    fun talkBackSeesOneSeekBarWithItsRangeAndItsStateInWords() {
        val shown = show()
        val node = node(shown)
        assertEquals("android.widget.SeekBar", node.className.toString())
        assertEquals(NAME, node.contentDescription.toString())
        assertEquals("15 degrees", node.stateDescription.toString())
        assertEquals(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, node.rangeInfo.type)
        assertEquals(listOf(0f, 60f, 15f), listOf(node.rangeInfo.min, node.rangeInfo.max, node.rangeInfo.current))
        val ids = node.actionList.map { it.id }
        assertTrue(AccessibilityAction.ACTION_SCROLL_FORWARD.id in ids)
        assertTrue(AccessibilityAction.ACTION_SCROLL_BACKWARD.id in ids)
        assertTrue(AccessibilityAction.ACTION_SET_PROGRESS.id in ids)
        assertFalse("no tap action: a tap does nothing", AccessibilityNodeInfo.ACTION_CLICK in ids)
    }

    @Test
    fun aSwipeMovesFiveDegreesAndIsSentAndAnnouncedAtOnce() {
        val shown = show()
        val node = node(shown)
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
        Thread.sleep(SETTLE_MS)
        assertEquals(20, shown.angle)
        assertEquals(listOf(20), shown.moved)
        assertEquals(listOf(20), shown.sent)
        assertEquals("20 degrees", node(shown).also { it.refresh() }.stateDescription.toString())
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))
        Thread.sleep(SETTLE_MS)
        assertEquals(10, shown.angle)
        assertEquals(listOf(20, 15, 10), shown.sent)
    }

    @Test
    fun setProgressTakesAnyWholeDegreeAndTheEndsOfferOneDirectionOnly() {
        val shown = show()
        val node = node(shown)
        assertTrue(node.performAction(SET, progress(33)))
        Thread.sleep(SETTLE_MS)
        assertEquals(33, shown.angle)
        assertTrue(node.performAction(SET, progress(60)))
        Thread.sleep(SETTLE_MS)
        val atFar = node(shown).actionList.map { it.id }
        assertFalse("nothing above 60", AccessibilityAction.ACTION_SCROLL_FORWARD.id in atFar)
        assertTrue(AccessibilityAction.ACTION_SCROLL_BACKWARD.id in atFar)
        assertFalse("a change to the same angle is no change", node.performAction(SET, progress(60)))
        assertTrue(node.performAction(SET, progress(0)))
        Thread.sleep(SETTLE_MS)
        val atNear = node(shown).actionList.map { it.id }
        assertFalse("nothing below 0", AccessibilityAction.ACTION_SCROLL_BACKWARD.id in atNear)
        assertEquals(listOf(33, 60, 0), shown.sent)
    }

    @Test
    fun aDisabledFanIsAnnouncedDisabledAndOffersNoAction() {
        val shown = show(index = 1)
        val node = node(shown)
        assertFalse(node.isEnabled)
        val ids = node.actionList.map { it.id }
        assertFalse(AccessibilityAction.ACTION_SCROLL_FORWARD.id in ids)
        assertFalse(AccessibilityAction.ACTION_SET_PROGRESS.id in ids)
        assertFalse(node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
        assertEquals(15, shown.angle)
    }

    private companion object {
        const val GALLERY = "app.hudcompanion.debug.KitSettingsGalleryActivity"
        val SET: Int = AccessibilityAction.ACTION_SET_PROGRESS.id
        const val NAME = "Head-up angle"
        const val PIVOT_DP = 52f
        const val ROOM_DP = 56f
        const val VALUE_OUT_DP = 36f
        const val TITLE_LINE_DP = 28f
        const val FAR = 60
        const val ZONE_AT = 0.6f
        const val DRAG_AT = 0.8f
        const val HANDLE_FILL_DP = 9f
        const val SWIPE_PX = 300f
        const val GAP_MS = 50L
        const val SETTLE_MS = 500L
        const val NIGHT_MS = 2_000L
        const val ALPHA_SHIFT = 24
    }
}
