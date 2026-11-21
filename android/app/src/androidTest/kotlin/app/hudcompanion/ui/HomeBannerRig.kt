// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.graphics.Rect
import android.view.View
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.kit.all
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.ui.pages.BannerHooks
import app.hudcompanion.ui.pages.HomeBanners
import app.hudcompanion.ui.pages.HomeFacts
import app.hudcompanion.ui.pages.HomePage

/** The clock of the banner selector that a test moves by hand (no sleeping through the 5 s and 30 s rules). */
internal class BannerClock {
    @Volatile var now = 0L
}

/**
 * The system answers a test pins for Home's banners (notifications, network); everything else is the shell's real
 * hooks (Try again, Enrol again, the system notification page).
 */
internal class PinnedHooks(
    private val real: BannerHooks,
    @Volatile var notifications: Boolean = true,
    @Volatile var network: Boolean = true,
) : BannerHooks by real {
    override fun notificationsEnabled(): Boolean = notifications

    override fun noNetwork(): Boolean = !network
}

/** Fixtures of [HomeBannersInstrumentedTest]: the banner on Home of a running shell, found by its views only. */
internal class HomeBannerRig(
    val rig: ShellRig,
    private val display: DisplayRig,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    fun facts(
        link: LinkRowState = LinkRowState.UP,
        glasses: GlassesState = GlassesState.G5_CONNECTED,
    ) = HomeFacts(link, null, glasses, BatteryPill.None)

    /** Puts a fresh selector on a clock the test moves into [home] (the page's own one reads the real clock). */
    fun selectorOn(home: HomePage): BannerClock {
        val clock = BannerClock()
        val field = HomePage::class.java.getDeclaredField("banners")
        field.isAccessible = true
        rig.onMain { field.set(home, HomeBanners { clock.now }) }
        return clock
    }

    /** Pins the system answers (notifications, network) on [home]; the shell's real hooks do the rest. */
    fun pinHooks(home: HomePage): PinnedHooks {
        val pinned = PinnedHooks(checkNotNull(home.hooks))
        rig.onMain { home.hooks = pinned }
        return pinned
    }

    /** Stops the shell's live feed of Home (it re-renders Home from the real link state at any time). */
    fun freezeFeed(activity: ShellActivity) {
        val field = ShellActivity::class.java.getDeclaredField("stopWatching")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST") // reason: the field is the shell's own `() -> Unit`
        val stop = field.get(activity) as () -> Unit
        rig.onMain { stop() }
    }

    /** The height of the status bar in dp: Home's content starts under it. */
    fun statusBarDp(activity: ShellActivity): Float =
        rig.onMain {
            val insets = activity.window.decorView.rootWindowInsets
            val top = insets?.getInsets(WindowInsets.Type.statusBars())?.top ?: 0
            top / activity.resources.displayMetrics.density
        }

    fun render(
        home: HomePage,
        facts: HomeFacts,
    ) {
        rig.onMain { home.render(facts) }
        rig.settle()
    }

    /** The one banner view in Home's slot, or null while the slot is empty. */
    fun banner(home: HomePage): View? =
        rig.onMain { if (home.banner.visibility == View.VISIBLE) home.banner.getChildAt(0) else null }

    /** Every shown text below [root], in tree order (on the main thread). */
    private fun shownTexts(root: View): List<String> =
        root.all<TextView>().filter { it.isShown && it.text.isNotBlank() }.map { it.text.toString() }

    fun texts(root: View): List<String> = rig.onMain { shownTexts(root) }

    /** Home's notice lines (T1.263b r2) outside the banner: must stay empty whatever banner shows. */
    fun noticesOutsideBanner(home: HomePage): List<String> =
        rig.onMain {
            val inBanner = shownTexts(home.banner).toMutableList()
            homeNotices(home).filter { !inBanner.remove(it) }
        }

    /** A real pointer tap in the middle of [view]. */
    fun tap(view: View) {
        val width = rig.onMain { view.width / view.resources.displayMetrics.density }
        rig.pages.tap(view, width / 2f)
        rig.settle()
    }

    /** Waits up to [ms] for [condition]; true when it held. */
    fun waitFor(
        ms: Long,
        condition: () -> Boolean,
    ): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (condition()) return true
            Thread.sleep(POLL_MS)
        }
        return condition()
    }

    /** The node with [text] in the window in front (a dialog, the enrolment screen), or null. */
    fun node(text: String): AccessibilityNodeInfo? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        return root.findAccessibilityNodeInfosByText(text).firstOrNull()
    }

    /** A real tap (`input tap`) in the middle of the window node [node]. */
    fun tapNode(node: AccessibilityNodeInfo) {
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        display.shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
        rig.settle()
    }

    fun editableShown(): Boolean = instrumentation.uiAutomation.rootInActiveWindow?.let(::hasEditable) ?: false

    private fun hasEditable(node: AccessibilityNodeInfo): Boolean =
        node.isEditable || (0 until node.childCount).any { index -> node.getChild(index)?.let(::hasEditable) == true }

    /** True when an activity whose class name ends in [name] is resumed. */
    fun resumed(name: String): Boolean =
        rig.onMain {
            ActivityLifecycleMonitorRegistry
                .getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .any { it.javaClass.name.endsWith(name) }
        }

    /** The activity the system has in front now, from `dumpsys` (to see the system's own pages). */
    fun top(): String =
        display
            .shell("dumpsys activity activities")
            .lines()
            .firstOrNull { "topResumedActivity" in it }
            .orEmpty()

    private companion object {
        const val POLL_MS = 200L
    }
}
