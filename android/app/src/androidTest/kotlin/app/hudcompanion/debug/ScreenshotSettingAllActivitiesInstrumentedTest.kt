// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.Switch
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.shell.ScreenCapture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * QA T1.371, row H on api36: "Allow screenshots" against every activity of the MERGED manifest (read from the
 * package manager, not from the source tree), each really launched and its window flags read.
 * Off (the default of a fresh install) = `FLAG_SECURE` on every one; on = on none; the switch on the Settings page
 * flips its own window at once and persists to the preference file on disk.
 */
class ScreenshotSettingAllActivitiesInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val opened = mutableListOf<Activity>()

    @Before
    fun fresh() {
        target.deleteSharedPreferences(FILE) // a fresh install has no such file
    }

    @After
    fun tearDown() {
        opened.forEach { instrumentation.runOnMainSync { it.finish() } }
        target.deleteSharedPreferences(FILE)
    }

    @Suppress("DEPRECATION") // reason: the flag-taking overload is API 33+, the minimum here is lower
    private fun declared(): List<String> =
        target.packageManager
            .getPackageInfo(
                target.packageName,
                PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS,
            ).activities
            .orEmpty()
            .map { it.name }

    private fun flagsOf(name: String): Int {
        val intent = Intent().setClassName(target, name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)
        opened += activity
        var flags = 0
        instrumentation.runOnMainSync { flags = activity.window.attributes.flags }
        return flags
    }

    private fun secure(flags: Int): Boolean = (flags and WindowManager.LayoutParams.FLAG_SECURE) != 0

    @Test
    fun theMergedManifestDeclaresTheKnownActivities() {
        val names = declared()
        val expected =
            listOf(
                "app.hudcompanion.shell.MainActivity",
                "app.hudcompanion.ui.RouterActivity",
                "app.hudcompanion.ui.StorageErrorActivity",
                "app.hudcompanion.ui.ShellActivity",
                "app.hudcompanion.debug.AboutActivity",
                "app.hudcompanion.debug.LinkSettingsActivity",
                "app.hudcompanion.debug.KitGalleryActivity",
                "app.hudcompanion.debug.KitFormsActivity",
                "app.hudcompanion.debug.KitBannersActivity",
                "app.hudcompanion.debug.KitSettingsGalleryActivity",
                "app.hudcompanion.debug.proto.PrototypeActivity",
                "app.hudcompanion.enroll.EnrollActivity",
            )
        assertEquals("activities of the merged manifest: $names", expected.sorted(), names.sorted())
    }

    @Test
    fun defaultOff_everyActivityIsFlagSecure() {
        assertFalse("fresh install default", ScreenCapture.allowed(target))
        val insecure = declared().filter { !secure(flagsOf(it)) }
        assertEquals("activities without FLAG_SECURE by default", emptyList<String>(), insecure)
    }

    @Test
    fun switchedOn_onlyTheEnrolmentScreenStaysFlagSecure_andItPersistsToDisk() {
        assertTrue(ScreenCapture.setAllowed(target, true))
        val xml = File(target.dataDir, "shared_prefs/$FILE.xml").readText()
        assertTrue("on disk: $xml", Regex("name=\"allow_screenshots\"\\s+value=\"true\"").containsMatchIn(xml))
        val secured = declared().filter { secure(flagsOf(it)) }
        // OPEN-S3-3 [operator 2026-11-05]: the enrolment screens are always FLAG_SECURE (T1.376a)
        assertEquals("activities FLAG_SECURE with the setting on", listOf(ENROL), secured)
    }

    /**
     * OPEN-S3-3 (T1.376a): the RE-1 step-1 dialog of Settings is a window of its own and FLAG_SECURE with the setting
     * on, while the Settings page under it is not. Planted negative: drop `ScreenCapture.secure` -> red.
     */
    @Test
    fun switchedOn_theReEnrolDialogIsStillFlagSecure() {
        assertTrue(ScreenCapture.setAllowed(target, true))
        val name = "app.hudcompanion.debug.LinkSettingsActivity"
        val page = instrumentation.startActivitySync(Intent().setClassName(target, name).addFlags(NEW_TASK))
        opened += page
        val settings = page as LinkSettingsActivity
        var flags = 0
        var pageFlags = 0
        instrumentation.runOnMainSync {
            val entry = tree(page.window.decorView).first { (it as? Button)?.text == target.getString(ENTRY) }
            entry.performClick()
            val dialog = checkNotNull(settings.reenrolDialog) { "no dialog" }
            flags = checkNotNull(dialog.window) { "no dialog window" }.attributes.flags
            pageFlags = page.window.attributes.flags
            dialog.dismiss()
        }
        assertFalse("the Settings page with the setting on", secure(pageFlags))
        assertTrue("the RE-1 dialog with the setting on", secure(flags))
    }

    private fun tree(root: View): List<View> {
        val group = root as? ViewGroup ?: return listOf(root)
        return listOf(root) + (0 until group.childCount).flatMap { tree(group.getChildAt(it)) }
    }

    @Test
    fun theSettingsSwitch_flipsItsOwnWindowAtOnce_andWritesTheFile() {
        val name = "app.hudcompanion.debug.LinkSettingsActivity"
        val page =
            instrumentation.startActivitySync(
                Intent().setClassName(target, name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        opened += page
        var row: Switch? = null
        instrumentation.runOnMainSync {
            row =
                tree(page.window.decorView).filterIsInstance<Switch>().first {
                    it.text.toString() == target.getString(R.string.app_settings_screenshots)
                }
        }
        val switch = checkNotNull(row)

        fun now(): Triple<Boolean, Boolean, Boolean> {
            var out = Triple(false, false, false)
            instrumentation.runOnMainSync {
                out = Triple(switch.isChecked, secure(page.window.attributes.flags), ScreenCapture.allowed(target))
            }
            return out
        }
        assertEquals("fresh: off, window secure, setting false", Triple(false, true, false), now())
        instrumentation.runOnMainSync { switch.performClick() }
        assertEquals("tapped on: window open at once", Triple(true, false, true), now())
        assertTrue(File(target.dataDir, "shared_prefs/$FILE.xml").readText().contains("value=\"true\""))
        instrumentation.runOnMainSync { switch.performClick() }
        assertEquals("tapped off: window secure again", Triple(false, true, false), now())
    }

    @Test
    fun anOpenScreenIsProtectedAgainWhenItResumesAfterTheSettingTurnedOff() {
        assertTrue(ScreenCapture.setAllowed(target, true))
        val name = "app.hudcompanion.debug.AboutActivity"
        val screen = instrumentation.startActivitySync(Intent().setClassName(target, name).addFlags(NEW_TASK))
        opened += screen

        fun secureNow(): Boolean {
            var out = false
            instrumentation.runOnMainSync { out = secure(screen.window.attributes.flags) }
            return out
        }
        assertFalse("setting on: the open screen can be captured", secureNow())
        assertTrue(ScreenCapture.setAllowed(target, false))
        instrumentation.runOnMainSync {
            instrumentation.callActivityOnPause(screen)
            instrumentation.callActivityOnResume(screen)
        }
        assertTrue("setting off: the screen is FLAG_SECURE again after its resume", secureNow())
    }

    private companion object {
        const val FILE = "app_settings"
        const val NEW_TASK = Intent.FLAG_ACTIVITY_NEW_TASK
        const val ENROL = "app.hudcompanion.enroll.EnrollActivity"
        val ENTRY = R.string.app_link_reenrol
    }
}
