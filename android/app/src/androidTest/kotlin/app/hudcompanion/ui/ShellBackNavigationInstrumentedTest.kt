// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.view.View
import androidx.test.runner.lifecycle.Stage
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.shell.kit.PageFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * T1.382b S2-3 (NAV-02, `10-phone-screens.md` section 3): Back with the system key on the device. A sub-page goes to
 * its parent (key and app-bar back button), a tab root to Home, Home's root leaves the app; each tab keeps its own page
 * (and its scroll) across tab changes; a re-tap of the selected tab scrolls its root to the top (the pop to the root
 * and the stacks above the roots: `PageStackTest`). Planted negatives: Back consumed on Home's root -> the app is not
 * left; no scroll on a re-tap -> the re-tap test fails.
 */
class ShellBackNavigationInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    private fun title(id: Int) = rig.target.getString(id)

    @Test
    fun backOnASubPageGoesToItsParent() {
        val activity = rig.show()
        rig.tapTab(activity, SETTINGS)
        rig.open(activity, PageId.LINK)
        assertEquals(title(R.string.app_link_title), rig.title(activity))
        rig.pressBack()
        assertEquals(title(R.string.app_settings_title), rig.title(activity))
        assertEquals(Stage.RESUMED, rig.stage(activity))
    }

    @Test
    fun theAppBarBackButtonOfASubPageGoesToItsParent() {
        val activity = rig.show()
        rig.tapTab(activity, SETTINGS)
        rig.open(activity, PageId.ABOUT)
        val back = checkNotNull(rig.onMain { rig.page(activity).appBar.backButton })
        rig.pages.tap(back, BACK_MIDDLE_DP)
        rig.settle()
        assertEquals(title(R.string.app_settings_title), rig.title(activity))
    }

    @Test
    fun backOnEveryTabRootOtherThanHomeGoesToHome() {
        val activity = rig.show()
        val home = rig.title(activity)
        for (tab in listOf(ASSISTANT, PLUGINS, SETTINGS)) {
            rig.tapTab(activity, tab)
            assertTrue("tab $tab did not open", rig.title(activity) != home)
            rig.pressBack()
            assertEquals("Back on tab $tab", home, rig.title(activity))
            assertEquals(Stage.RESUMED, rig.stage(activity))
        }
    }

    @Test
    fun backOnTheHomeRootLeavesTheApp() {
        val activity = rig.show()
        rig.pressBack()
        val end = System.currentTimeMillis() + LEAVE_MS
        while (rig.stage(activity) == Stage.RESUMED && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        val stage = rig.stage(activity)
        assertTrue("Back on Home kept the shell in front: $stage", stage in LEFT)
    }

    /** Settings' root, made taller than the window and scrolled down by [SCROLLED_PX]. */
    private fun scrolledSettings(activity: ShellActivity): PageFrame {
        rig.tapTab(activity, SETTINGS)
        val root = rig.onMain { rig.page(activity) }
        rig.onMain { root.addBlock(View(activity).apply { minimumHeight = TALL_PX }) }
        rig.settle()
        rig.onMain { root.scroll.scrollTo(0, SCROLLED_PX) }
        rig.settle()
        assertTrue("the root did not scroll", rig.onMain { root.scroll.scrollY } > 0)
        return root
    }

    // The bar is hidden on sub-pages (PS-20), so a tab's pages above its root are left by Back only; the stacks above
    // the roots are PageStackTest's (JVM). On the device: each tab keeps its own page and where it was scrolled to.
    @Test
    fun eachTabKeepsItsOwnPageAcrossTabChanges() {
        val activity = rig.show()
        val root = scrolledSettings(activity)
        rig.tapTab(activity, HOME)
        assertTrue("Home is not in front", rig.onMain { rig.page(activity) } !== root)
        rig.tapTab(activity, SETTINGS)
        assertTrue("Settings came back as a new page", rig.onMain { rig.page(activity) } === root)
        assertEquals("Settings lost its place", SCROLLED_PX, rig.onMain { root.scroll.scrollY })
    }

    @Test
    fun aReTapOfTheSelectedTabScrollsItsRootToTheTop() {
        val activity = rig.show()
        val root = scrolledSettings(activity)
        rig.tapTab(activity, SETTINGS)
        assertEquals(title(R.string.app_settings_title), rig.title(activity))
        assertEquals("the re-tap did not scroll the root to the top", 0, rig.onMain { root.scroll.scrollY })
    }

    private companion object {
        const val HOME = 0
        const val ASSISTANT = 1
        const val PLUGINS = 2
        const val SETTINGS = 3
        const val BACK_MIDDLE_DP = 24f
        const val TALL_PX = 6000
        const val SCROLLED_PX = 800
        const val LEAVE_MS = 5_000L
        const val POLL_MS = 100L
        val LEFT = setOf(Stage.PAUSED, Stage.STOPPED, Stage.DESTROYED)
    }
}
