// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.app.Activity
import android.content.Intent
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.ScreenCapture
import org.junit.rules.ExternalResource

/**
 * Opens the debug kit gallery for the kit tests, one at a time, at a [Viewport] set by T1.380's [DisplayRig] (which
 * must be the outer rule: it puts the display back after this rule closed the gallery). [show] FINISHES the open
 * gallery before the display changes and then starts a new one with `Instrumentation.startActivitySync`, as the
 * conformance pilot rig does: a gallery left open is brought to the front by a second `FLAG_ACTIVITY_NEW_TASK` start
 * instead of being created again, so a wait for a new instance never ends (KB
 * `kit-gallery-second-start-brings-old-task.md`). Lets the gallery be captured (it is `FLAG_SECURE` otherwise) and
 * puts that back.
 */
class KitRig(
    private val display: DisplayRig,
    private val screen: String = GALLERY,
    private val notifications: NotificationsOn? = null,
) : ExternalResource() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private var open: Activity? = null

    override fun before() {
        notifications?.enable() // T1.383b r10: a screen with Home's real hooks opens with the notifications on
        ScreenCapture.setAllowed(target, true)
    }

    /** Closes the open gallery, sets [viewport] and opens a fresh gallery in it. */
    fun show(
        viewport: Viewport,
        subPage: Boolean = false,
    ): Activity {
        close()
        display.apply(viewport)
        awaitConfiguration(viewport)
        return open(subPage)
    }

    /**
     * Checks that the app process has the font scale and density of [viewport] before the gallery opens. Since the
     * font scale write-back race (`DisplayRig.settleFont`) `DisplayRig.apply` returns only after the font scale held
     * in the process; this wait stays as the density check and a guard (seen on api36 before that fix: "after
     * 10000 ms the app process has font 1.0, 320 dpi, not 360x640-font150").
     */
    private fun awaitConfiguration(viewport: Viewport) {
        val start = System.currentTimeMillis()
        while (!reached(viewport) && System.currentTimeMillis() - start < CONFIG_MS) Thread.sleep(POLL_MS)
        val config = target.applicationContext.resources.configuration
        check(reached(viewport)) {
            "after $CONFIG_MS ms the app process has font ${config.fontScale}, ${config.densityDpi} dpi, " +
                "not ${viewport.label} at $DENSITY_DPI dpi"
        }
        println("T1379A ${viewport.label} reached the app process after ${System.currentTimeMillis() - start} ms")
    }

    private fun reached(viewport: Viewport): Boolean {
        val config = target.applicationContext.resources.configuration
        return config.fontScale == viewport.fontScale && config.densityDpi == DENSITY_DPI
    }

    /** Opens a fresh gallery at the current display (the open one is finished first) and returns it, laid out. */
    fun open(subPage: Boolean = false): Activity {
        close()
        val intent =
            Intent()
                .setClassName(target, screen)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(SUB_PAGE, subPage)
        return instrumentation.startActivitySync(intent).also {
            open = it
            Thread.sleep(SETTLE_MS) // layout, insets and the first frame
        }
    }

    /** Finishes the open gallery and waits until it is destroyed. */
    fun close() {
        val shown = open ?: return
        open = null
        instrumentation.runOnMainSync { shown.finish() }
        val end = System.currentTimeMillis() + CLOSE_MS
        while (!shown.isDestroyed && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
    }

    override fun after() {
        close()
        ScreenCapture.setAllowed(target, false)
        target.deleteSharedPreferences("app_settings")
    }

    companion object {
        const val FORMS = "app.hudcompanion.debug.KitFormsActivity"
        const val BANNERS = "app.hudcompanion.debug.KitBannersActivity"
        const val GALLERY = "app.hudcompanion.debug.KitGalleryActivity"
        const val SUB_PAGE = "sub_page"
        const val SETTLE_MS = 1_000L
        const val CLOSE_MS = 5_000L
        const val CONFIG_MS = 10_000L
        const val DENSITY_DPI = 320 // the fixed density of DisplayRig
        const val POLL_MS = 100L
    }
}

/** The bounds of [this] in dp from the window's top-left corner. */
fun View.boundsDp(): RectF {
    val at = IntArray(2)
    getLocationInWindow(at)
    val d = resources.displayMetrics.density
    return RectF(at[0] / d, at[1] / d, (at[0] + width) / d, (at[1] + height) / d)
}

fun View.dp(px: Int): Float = px / resources.displayMetrics.density

/** Every view below [this] and [this] itself, in tree order. */
fun View.allViews(): List<View> =
    listOf(this) +
        (
            (this as? ViewGroup)?.let { group ->
                (0 until group.childCount).flatMap { group.getChildAt(it).allViews() }
            }
                ?: emptyList()
        )

/** Every view below [this] (and itself) of type [T], in tree order. */
inline fun <reified T : View> View.all(): List<T> = allViews().filterIsInstance<T>()
