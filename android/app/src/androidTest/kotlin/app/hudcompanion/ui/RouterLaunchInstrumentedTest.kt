// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.enroll.EnrollActivity
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.shell.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * T1.382a (PS-00, D4 entry path): every row starts the way the user starts, with the launcher intent of the installed
 * package (`getLaunchIntentForPackage`, a new task), never `ActivityScenario.launch(RouterActivity)`. The build here is
 * the debug variant, so the release configuration is walked through `RouterTestHome.name` (debug only, SEC S-2; the
 * class `router_home_screen` names in the main source set: the shell, T1.382b). Rows: not enrolled -> PS-10 first run;
 * revoked -> PS-10 revoked variant; enrolled ->
 * Home; a store that throws -> PS-17 F6 with Try again and Close, never the paste input; a slow store still opens
 * exactly one screen; every build opens the shell as its one enrolled target (T1.383a).
 * Planted negative: an empty `shell_start_screen` (what release had) opens nothing, so every launch row times out.
 */
class RouterLaunchInstrumentedTest {
    private class Stores(
        private val enrolled: () -> Boolean = { false },
        private val revoked: () -> Boolean = { false },
    ) : EnrolStarter {
        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = enrolled.invoke()

        override fun revoked(): Boolean = revoked.invoke()

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult = error("no enrolment attempt in this test")
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val monitors = mutableListOf<Instrumentation.ActivityMonitor>()
    private val opened = mutableListOf<Activity>()

    @After
    fun tearDown() {
        opened.forEach { instrumentation.runOnMainSync { it.finish() } }
        monitors.forEach { instrumentation.removeMonitor(it) }
        EnrolStarter.testStarter = null
        RouterTestHome.name = null
    }

    private fun monitor(name: String) = instrumentation.addMonitor(name, null, false).also { monitors += it }

    private fun Instrumentation.ActivityMonitor.wait(ms: Long): Activity? =
        waitForActivityWithTimeout(ms)?.also { opened += it }

    /** The launcher icon of the installed app, as the launcher starts it. */
    private fun tapIcon(stores: Stores) {
        EnrolStarter.testStarter = stores
        val launch = checkNotNull(target.packageManager.getLaunchIntentForPackage(target.packageName)) { "no icon" }
        assertEquals(MainActivity::class.java.name, launch.component?.className)
        target.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    private fun views(root: View): List<View> {
        val group = root as? ViewGroup ?: return listOf(root)
        return listOf(root) + (0 until group.childCount).flatMap { views(group.getChildAt(it)) }
    }

    private fun tree(screen: Activity): List<View> {
        var all = emptyList<View>()
        instrumentation.runOnMainSync { all = views(screen.window.decorView) }
        return all
    }

    private fun texts(screen: Activity): List<String> =
        tree(screen).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }

    private fun click(
        screen: Activity,
        label: Int,
    ) {
        val button = tree(screen).filterIsInstance<Button>().first { it.text == target.getString(label) }
        instrumentation.runOnMainSync { button.performClick() }
    }

    @Test
    fun notEnrolled_theIconOpensTheFirstRunEnrolmentScreen() {
        val enrol = monitor(EnrollActivity::class.java.name)
        val fail = monitor(StorageErrorActivity::class.java.name)
        val home = monitor(ShellActivity::class.java.name)
        tapIcon(Stores())
        val screen = checkNotNull(enrol.wait(LONG_MS)) { "PS-10 did not open" }
        assertNull("PS-10 got a link", screen.intent.data)
        assertNull("the storage error opened", fail.wait(SHORT_MS))
        assertNull("Home opened on a phone not enrolled", home.wait(SHORT_MS))
    }

    @Test
    fun revoked_theIconOpensTheEnrolmentScreenNotHome() {
        val enrol = monitor(EnrollActivity::class.java.name)
        val home = monitor(ShellActivity::class.java.name)
        RouterTestHome.name = ShellActivity::class.java.name
        tapIcon(Stores(enrolled = { true }, revoked = { true }))
        assertNotNull("PS-10 (revoked variant) did not open", enrol.wait(LONG_MS))
        assertNull("Home opened on a revoked phone", home.wait(SHORT_MS))
    }

    @Test
    fun enrolled_inTheReleaseConfigurationTheIconOpensHome() {
        val enrol = monitor(EnrollActivity::class.java.name)
        val home = monitor(ShellActivity::class.java.name)
        RouterTestHome.name = ShellActivity::class.java.name
        tapIcon(Stores(enrolled = { true }))
        val screen = checkNotNull(home.wait(LONG_MS)) { "Home did not open" }
        val appName = target.applicationInfo.loadLabel(target.packageManager).toString()
        assertTrue("Home shows its title", texts(screen).contains(appName))
        assertNull("the enrolment screen opened on an enrolled phone", enrol.wait(SHORT_MS))
    }

    @Test
    fun debugAndPrototypeBuildsOpenTheShellAsTheOneEnrolledTarget() {
        assertEquals(ShellActivity::class.java.name, target.getString(R.string.router_home_screen))
    }

    @Test
    fun aStoreThatThrowsShowsTheStorageErrorWithTryAgainAndCloseAndNoPasteField() {
        val enrol = monitor(EnrollActivity::class.java.name)
        val fail = monitor(StorageErrorActivity::class.java.name)
        tapIcon(Stores(enrolled = { error("sealed store unreadable") }))
        val screen = checkNotNull(fail.wait(LONG_MS)) { "PS-17 F6 did not open" }
        val shown = texts(screen)
        assertTrue(shown.toString(), shown.contains(target.getString(R.string.app_enrol_storage_title)))
        assertTrue(shown.toString(), shown.contains(target.getString(R.string.app_enrol_storage_error)))
        assertTrue(shown.toString(), shown.contains(target.getString(R.string.app_enrol_try_again)))
        assertTrue(shown.toString(), shown.contains(target.getString(R.string.app_enrol_close)))
        assertFalse("a paste field on PS-17 F6", tree(screen).any { it is EditText })
        assertNull("the enrolment screen opened", enrol.wait(SHORT_MS))
        assertFalse("the message of the failure on the screen", shown.any { "unreadable" in it })
    }

    @Test
    fun tryAgainRunsTheRouterAgainAndCloseLeaves() {
        val broken = AtomicBoolean(true)
        val enrol = monitor(EnrollActivity::class.java.name)
        val fail = monitor(StorageErrorActivity::class.java.name)
        tapIcon(Stores(enrolled = { if (broken.get()) error("sealed store unreadable") else false }))
        val screen = checkNotNull(fail.wait(LONG_MS)) { "PS-17 F6 did not open" }
        broken.set(false)
        click(screen, R.string.app_enrol_try_again)
        assertNotNull("Try again did not route on", enrol.wait(LONG_MS))
        val end = System.currentTimeMillis() + LONG_MS
        while (!screen.isFinishing && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("F6 stayed after Try again", screen.isFinishing)
    }

    @Test
    fun closeFinishesTheStorageErrorScreen() {
        val fail = monitor(StorageErrorActivity::class.java.name)
        tapIcon(Stores(enrolled = { error("sealed store unreadable") }))
        val screen = checkNotNull(fail.wait(LONG_MS)) { "PS-17 F6 did not open" }
        click(screen, R.string.app_enrol_close)
        val end = System.currentTimeMillis() + LONG_MS
        while (!screen.isFinishing && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("Close did not finish F6", screen.isFinishing)
    }

    @Test
    fun aSlowStoreStillOpensExactlyOneScreenAfterTheHold() {
        val gate = CountDownLatch(1)
        val enrol = monitor(EnrollActivity::class.java.name)
        val home = monitor(ShellActivity::class.java.name)
        RouterTestHome.name = ShellActivity::class.java.name
        tapIcon(Stores(enrolled = { gate.await(LONG_MS, TimeUnit.MILLISECONDS).let { true } }))
        Thread.sleep(Router.HOLD_MS + SHORT_MS) // the read outlasts the hold
        assertEquals("a screen opened before the stores answered", 0, home.hits + enrol.hits)
        gate.countDown()
        assertNotNull("Home did not open after the slow read", home.wait(LONG_MS))
        assertNull("a second screen opened", enrol.wait(SHORT_MS))
        assertEquals(1, home.hits)
    }

    private companion object {
        const val LONG_MS = 10_000L
        const val SHORT_MS = 1_500L
        const val POLL_MS = 100L
    }
}
