// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.SectionHeader
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * Screenshots of the debug kit gallery for the comparison with the approved mockups (`T1380SHOT` lines in logcat,
 * rebuilt by the QA from the laptop's build directory): 412 x 915 at font 100 %, 360 x 640 at font 200 % (top and
 * scrolled to the switch rows), and 412 x 915 in the dark theme (set with `cmd uimode`).
 */
class KitGalleryScreenshotsInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val harness = ScreenConformance()
    private val nightBefore = display.shell("cmd uimode night").trim()

    @After
    fun backToTheNightModeOfBefore() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun shoot(
        name: String,
        viewport: Viewport,
        scrollToSwitches: Boolean = false,
    ) {
        val activity = rig.show(viewport)
        if (scrollToSwitches) {
            val page = activity.findViewById<View>(android.R.id.content).all<PageFrame>().single()
            val header = page.all<SectionHeader>()[1]
            InstrumentationRegistry
                .getInstrumentation()
                .runOnMainSync { page.scroll.scrollTo(0, header.top) }
            Thread.sleep(SETTLE_MS)
        }
        assertTrue(harness.shoot("kit-gallery-$name-${viewport.label}", logcat = true).length() > 0)
    }

    @Test
    fun theGalleryAt412x915Font100() = shoot("light", Viewport.REFERENCE)

    @Test
    fun theGalleryAt360x640Font200() = shoot("light", Viewport.SMALL_200)

    @Test
    fun theGalleryAt360x640Font200ScrolledToTheSwitchRows() = shoot("light-scrolled", Viewport.SMALL_200, true)

    @Test
    fun theGalleryAt412x915Dark() {
        display.shell("cmd uimode night yes")
        Thread.sleep(SETTLE_MS * 2)
        shoot("dark", Viewport.REFERENCE)
    }

    private companion object {
        const val SETTLE_MS = 1_000L
    }
}
