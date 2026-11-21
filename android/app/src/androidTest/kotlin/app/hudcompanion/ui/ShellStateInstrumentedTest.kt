// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.Parcel
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.uitokens.generated.Color.PhoneDark
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import kotlin.math.abs

/**
 * T1.382b, the shell across configuration changes and process death: a recreate, a switch to the dark theme (the
 * system recreates the screen) and a rotation request (the shell stays portrait) keep the selected tab and its back
 * stack; the saved-instance bundle survives the parcel round trip a process death makes and restores the same state.
 * Planted negative: no saved state -> the recreated shell opens Home.
 */
class ShellStateInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val nightBefore = display.shell("cmd uimode night").trim()
    private val rotationBefore = setting("user_rotation")
    private val autoRotateBefore = setting("accelerometer_rotation")
    private val extra = mutableListOf<ShellActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    private fun setting(name: String): String =
        display.shell("settings get system $name").trim().takeIf { it.isNotEmpty() && it != "null" } ?: "0"

    @After
    fun putBack() {
        extra.forEach { instrumentation.runOnMainSync { it.finish() } }
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
        display.shell("settings put system user_rotation $rotationBefore")
        display.shell("settings put system accelerometer_rotation $autoRotateBefore")
    }

    /** The resumed shell that is not [old] (the recreated instance), waited for. */
    private fun recreated(old: ShellActivity): ShellActivity {
        val end = System.currentTimeMillis() + WAIT_MS
        while (System.currentTimeMillis() < end) {
            val now =
                rig.onMain {
                    ActivityLifecycleMonitorRegistry
                        .getInstance()
                        .getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<ShellActivity>()
                        .firstOrNull { it !== old }
                }
            if (now != null) return now.also { extra += it }
            Thread.sleep(POLL_MS)
        }
        error("no new shell after the configuration change")
    }

    /** Settings with the Link page open: a state that differs from a fresh shell in tab and stack. */
    private fun settingsLink(): ShellActivity {
        val activity = rig.show()
        rig.tapTab(activity, SETTINGS)
        rig.open(activity, PageId.LINK)
        return activity
    }

    private fun assertSettingsLinkKept(activity: ShellActivity) {
        rig.settle()
        assertEquals(rig.target.getString(R.string.app_link_title), rig.title(activity))
        rig.pressBack()
        assertEquals(rig.target.getString(R.string.app_settings_title), rig.title(activity))
        assertEquals(listOf(false, false, false, true), rig.onMain { rig.bar(activity).cells.map { it.isSelected } })
    }

    @Test
    fun aRecreateKeepsTheTabAndItsBackStack() {
        val old = settingsLink()
        instrumentation.runOnMainSync { old.recreate() }
        assertSettingsLinkKept(recreated(old))
    }

    @Test
    fun theDarkThemeRecreatesTheShellWithItsStateAndTheDarkColours() {
        display.shell("cmd uimode night no")
        val old = settingsLink()
        display.shell("cmd uimode night yes")
        val dark = recreated(old)
        val night = rig.onMain { dark.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK }
        assertEquals(Configuration.UI_MODE_NIGHT_YES, night)
        assertSettingsLinkKept(dark)
        val bar = rig.onMain { rig.bar(dark) }
        val ink = rig.pages.pixel(rig.pages.screenshot(), bar, BAR_EMPTY_X_DP, BAR_EMPTY_Y_DP)
        val want = PhoneDark.SURFACE.toInt()
        val same = listOf(Color::red, Color::green, Color::blue).all { abs(it(ink) - it(want)) <= COLOUR_SLACK }
        assertTrue("the bar is not the dark surface: ${Integer.toHexString(ink)}", same)
    }

    @Test
    fun aRotationRequestKeepsTheShellPortraitWithItsState() {
        val activity = settingsLink()
        display.shell("settings put system accelerometer_rotation 0")
        display.shell("settings put system user_rotation 1")
        Thread.sleep(ROTATE_MS)
        val shell =
            rig.onMain {
                ActivityLifecycleMonitorRegistry
                    .getInstance()
                    .getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<ShellActivity>()
                    .single()
            }
        if (shell !== activity) extra += shell
        val orientation = rig.onMain { shell.resources.configuration.orientation }
        assertEquals("the shell turned", Configuration.ORIENTATION_PORTRAIT, orientation)
        assertSettingsLinkKept(shell)
    }

    @Test
    fun theSavedStateSurvivesTheParcelOfAProcessDeath() {
        val activity = settingsLink()
        val saved = Bundle()
        instrumentation.runOnMainSync { instrumentation.callActivityOnSaveInstanceState(activity, saved) }
        val parcel = Parcel.obtain()
        val bytes =
            try {
                saved.writeToParcel(parcel, 0)
                parcel.marshall()
            } finally {
                parcel.recycle()
            }
        val back = Parcel.obtain()
        val restored =
            try {
                back.unmarshall(bytes, 0, bytes.size)
                back.setDataPosition(0)
                Bundle.CREATOR.createFromParcel(back)
            } finally {
                back.recycle()
            }
        val nav = PageStack.decode(restored.getString(ShellActivity.STATE))
        assertEquals(PageId.SETTINGS, nav.tab)
        assertEquals(listOf(PageId.SETTINGS, PageId.LINK), nav.stack(PageId.SETTINGS))
        assertTrue("the state was not in the bundle", restored.containsKey(ShellActivity.STATE))
    }

    private companion object {
        const val SETTINGS = 3
        const val WAIT_MS = 10_000L
        const val POLL_MS = 100L
        const val ROTATE_MS = 3_000L
        const val COLOUR_SLACK = 8

        /** A point of the bar between two icons, away from the top line: the bar's own fill. */
        const val BAR_EMPTY_X_DP = 4f
        const val BAR_EMPTY_Y_DP = 32f
    }
}
