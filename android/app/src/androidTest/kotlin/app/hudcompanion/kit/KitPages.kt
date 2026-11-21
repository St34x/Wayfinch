// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.app.Activity
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import kotlin.math.abs

/**
 * Shows a page the test builds (instead of the debug gallery) at a [Viewport], taps it with real pointer events and
 * reads pixels from a screenshot. Used by the kit tests that need a state the gallery does not have: very long texts,
 * a disabled row, a right-to-left layout, two cards one above the other.
 */
class KitPages(
    private val rig: KitRig,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** Opens a fresh gallery at [viewport], replaces its content with [build]'s page and returns both, laid out. */
    fun show(
        viewport: Viewport,
        build: (Activity, KitStyle) -> PageFrame,
    ): Pair<Activity, PageFrame> {
        val activity = rig.show(viewport)
        var page: PageFrame? = null
        instrumentation.runOnMainSync {
            page = build(activity, KitStyle(activity))
            activity.setContentView(page)
        }
        Thread.sleep(SETTLE_MS)
        return activity to checkNotNull(page)
    }

    /** Runs [change] on the main thread and waits for the next layout pass. */
    fun change(change: () -> Unit) {
        instrumentation.runOnMainSync(change)
        Thread.sleep(SETTLE_MS)
    }

    /** One real tap at [xDp] from the left edge of [view] and [yDp] from its top (default: the middle). */
    fun tap(
        view: View,
        xDp: Float,
        yDp: Float = view.height / view.resources.displayMetrics.density / 2f,
    ) {
        val d = view.resources.displayMetrics.density
        val at = IntArray(2)
        view.getLocationOnScreen(at)
        val x = at[0] + xDp * d
        val y = at[1] + yDp * d
        val down = SystemClock.uptimeMillis()
        instrumentation.sendPointerSync(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0))
        instrumentation.sendPointerSync(MotionEvent.obtain(down, down + TAP_MS, MotionEvent.ACTION_UP, x, y, 0))
    }

    /** The whole display as a bitmap (the window must allow capture, see [KitRig]). */
    fun screenshot(): Bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "no screenshot" }

    /** The colour of the pixel at [xDp], [yDp] from the top-left corner of [view]. */
    fun pixel(
        shot: Bitmap,
        view: View,
        xDp: Float,
        yDp: Float,
    ): Int {
        val d = view.resources.displayMetrics.density
        val at = IntArray(2)
        view.getLocationOnScreen(at)
        return shot.getPixel((at[0] + xDp * d).toInt(), (at[1] + yDp * d).toInt())
    }

    /** True when some pixel within 1.5 dp of the point differs from [background] (something is drawn there). */
    fun hasInk(
        shot: Bitmap,
        view: View,
        at: DpPoint,
        background: Int,
    ): Boolean {
        val d = view.resources.displayMetrics.density
        val steps = (INK_RADIUS_DP * d).toInt()
        val origin = IntArray(2).also { view.getLocationOnScreen(it) }
        return (-steps..steps).any { dx ->
            (-steps..steps).any { dy ->
                val x = origin[0] + at.x * d + dx
                val y = origin[1] + at.y * d + dy
                differs(shot.getPixel(x.toInt(), y.toInt()), background)
            }
        }
    }

    /** How many pixels of exactly [color] lie in [view]'s bounds grown by [marginDp] on every side. */
    fun countPixels(
        shot: Bitmap,
        view: View,
        color: Int,
        marginDp: Int,
    ): Int {
        val d = view.resources.displayMetrics.density
        val at = IntArray(2).also { view.getLocationOnScreen(it) }
        val grow = (marginDp * d).toInt()
        val xs = (at[0] - grow).coerceAtLeast(0) until (at[0] + view.width + grow).coerceAtMost(shot.width)
        val ys = (at[1] - grow).coerceAtLeast(0) until (at[1] + view.height + grow).coerceAtMost(shot.height)
        return xs.sumOf { x -> ys.count { y -> (shot.getPixel(x, y) and RGB) == (color and RGB) } }
    }

    private fun differs(
        a: Int,
        b: Int,
    ): Boolean {
        val channels = listOf(16, 8, 0).map { abs(((a shr it) and 0xFF) - ((b shr it) and 0xFF)) }
        return channels.sum() > INK_DISTANCE
    }

    private companion object {
        const val SETTLE_MS = 800L
        const val TAP_MS = 50L
        const val INK_DISTANCE = 120
        const val INK_RADIUS_DP = 1.5f
        const val RGB = 0xFFFFFF
    }
}

/** A point in dp from the top-left corner of a view. */
data class DpPoint(
    val x: Float,
    val y: Float,
)

/** WCAG 2.x contrast ratio of two opaque colours. */
fun contrast(
    a: Int,
    b: Int,
): Double {
    val la = luminance(a)
    val lb = luminance(b)
    return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
}

private fun luminance(color: Int): Double {
    fun channel(shift: Int): Double {
        val v = ((color shr shift) and 0xFF) / 255.0
        return if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
}
