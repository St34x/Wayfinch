// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.view.KeyEvent
import android.view.Surface
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.enroll.EnrollActivity
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.shell.ScreenCapture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Break-it rows of the launch router (PS-00): the launcher intent twice, a rotation and a recreate while the splash
 * is held, a revoked-flag read that throws on an enrolled phone, Back from Home, and the screens the user sees
 * (screenshots of the held splash, of the first screen after the hold, and of the first-run screen).
 */
class RouterLaunchEdgesInstrumentedTest {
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
    private var allowedBefore = false

    @Before
    fun setUp() {
        allowedBefore = ScreenCapture.allowed(target)
    }

    @After
    fun tearDown() {
        runCatching { instrumentation.uiAutomation.setRotation(UNFREEZE_ROTATION) }
        opened.forEach { instrumentation.runOnMainSync { it.finish() } }
        monitors.forEach { instrumentation.removeMonitor(it) }
        ScreenCapture.setAllowed(target, allowedBefore)
        EnrolStarter.testStarter = null
        RouterTestHome.name = null
    }

    private fun monitor(name: String) = instrumentation.addMonitor(name, null, false).also { monitors += it }

    private fun Instrumentation.ActivityMonitor.wait(ms: Long): Activity? =
        waitForActivityWithTimeout(ms)?.also { opened += it }

    private fun tapIcon(stores: Stores) {
        EnrolStarter.testStarter = stores
        launcher(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }

    private fun launcher(flags: Int) {
        val launch = checkNotNull(target.packageManager.getLaunchIntentForPackage(target.packageName)) { "no icon" }
        target.startActivity(launch.addFlags(flags))
    }

    @Test
    fun theSplashThenTheFirstScreenAreShownAndSaved() {
        ScreenCapture.setAllowed(target, true) // FLAG_SECURE would make every shot black
        val gate = CountDownLatch(1)
        val enrol = monitor(EnrollActivity::class.java.name)
        tapIcon(Stores(enrolled = { gate.await(LONG_MS, TimeUnit.MILLISECONDS).let { false } }))
        val shots = ScreenConformance()
        Thread.sleep(SPLASH_SHOT_MS) // inside the hold: the system splash must still be up
        shots.shoot("start-splash", logcat = true)
        Thread.sleep(Router.HOLD_MS) // past the hold, the read still pending: the router window shows
        shots.shoot("start-after-hold", logcat = true)
        assertEquals("a screen opened before the stores answered", 0, enrol.hits)
        gate.countDown()
        val screen = checkNotNull(enrol.wait(LONG_MS)) { "PS-10 did not open" }
        Thread.sleep(SETTLE_MS)
        shots.shoot("start-first-run", logcat = true)
        assertNull("PS-10 got a link", screen.intent.data)
    }

    @Test
    fun theStorageErrorScreenIsShownAndSaved() {
        ScreenCapture.setAllowed(target, true)
        val fail = monitor(StorageErrorActivity::class.java.name)
        tapIcon(Stores(enrolled = { error("sealed store unreadable") }))
        checkNotNull(fail.wait(LONG_MS)) { "PS-17 F6 did not open" }
        Thread.sleep(SETTLE_MS)
        ScreenConformance().shoot("start-storage-error", logcat = true)
    }

    @Test
    fun enrolledButTheRevokedFlagThrowsShowsTheStorageErrorNeverThePasteInput() {
        RouterTestHome.name = ShellActivity::class.java.name
        val enrol = monitor(EnrollActivity::class.java.name)
        val home = monitor(ShellActivity::class.java.name)
        val fail = monitor(StorageErrorActivity::class.java.name)
        tapIcon(Stores(enrolled = { true }, revoked = { error("flag store unreadable") }))
        assertNotNull("PS-17 F6 did not open", fail.wait(LONG_MS))
        assertNull("the paste screen opened on an enrolled phone", enrol.wait(SHORT_MS))
        assertNull("Home opened although the revoked flag could not be read", home.wait(SHORT_MS))
    }

    @Test
    fun theLauncherTwiceInARowOpensHomeOnceAndNeverThePasteScreen() {
        RouterTestHome.name = ShellActivity::class.java.name
        val enrol = monitor(EnrollActivity::class.java.name)
        val home = monitor(ShellActivity::class.java.name)
        val router = monitor(RouterActivity::class.java.name)
        EnrolStarter.testStarter = Stores(enrolled = { true })
        // what a launcher sends: a new task, no CLEAR_TASK, so the second tap meets the task of the first
        launcher(Intent.FLAG_ACTIVITY_NEW_TASK)
        assertNotNull("Home did not open", home.wait(LONG_MS))
        launcher(Intent.FLAG_ACTIVITY_NEW_TASK)
        Thread.sleep(Router.HOLD_MS + SHORT_MS)
        assertNull("the paste screen opened on an enrolled phone", enrol.wait(SHORT_MS))
        assertEquals("the second tap started a second router", 1, router.hits)
        assertEquals("Home opened twice", 1, home.hits)
    }

    @Test
    fun theLauncherTwiceWhileTheStoresAreSlowOpensExactlyOneScreen() {
        RouterTestHome.name = ShellActivity::class.java.name
        val gate = CountDownLatch(1)
        val enrol = monitor(EnrollActivity::class.java.name)
        val home = monitor(ShellActivity::class.java.name)
        EnrolStarter.testStarter = Stores(enrolled = { gate.await(LONG_MS, TimeUnit.MILLISECONDS).let { true } })
        launcher(Intent.FLAG_ACTIVITY_NEW_TASK)
        Thread.sleep(SHORT_MS)
        launcher(Intent.FLAG_ACTIVITY_NEW_TASK)
        Thread.sleep(SHORT_MS)
        gate.countDown()
        assertNotNull("Home did not open", home.wait(LONG_MS))
        assertNull("the paste screen opened on an enrolled phone", enrol.wait(SHORT_MS))
        assertEquals("Home opened more than once", 1, home.hits)
    }

    @Test
    fun aRotationDuringTheHoldStillEndsOnExactlyOneScreen() {
        RouterTestHome.name = ShellActivity::class.java.name
        val gate = CountDownLatch(1)
        val enrol = monitor(EnrollActivity::class.java.name)
        val home = monitor(ShellActivity::class.java.name)
        tapIcon(Stores(enrolled = { gate.await(LONG_MS, TimeUnit.MILLISECONDS).let { true } }))
        Thread.sleep(SPLASH_SHOT_MS)
        instrumentation.uiAutomation.setRotation(Surface.ROTATION_90)
        Thread.sleep(SETTLE_MS)
        instrumentation.uiAutomation.setRotation(Surface.ROTATION_0)
        gate.countDown()
        assertNotNull("Home did not open after the rotation", home.wait(LONG_MS))
        assertNull("the paste screen opened on an enrolled phone", enrol.wait(SHORT_MS))
        assertEquals(1, home.hits)
    }

    @Test
    fun aRecreateOfTheRouterDuringTheHoldStillEndsOnExactlyOneScreen() {
        RouterTestHome.name = ShellActivity::class.java.name
        val gate = CountDownLatch(1)
        val enrol = monitor(EnrollActivity::class.java.name)
        val home = monitor(ShellActivity::class.java.name)
        val router = monitor(RouterActivity::class.java.name)
        tapIcon(Stores(enrolled = { gate.await(LONG_MS, TimeUnit.MILLISECONDS).let { true } }))
        val held = checkNotNull(router.wait(LONG_MS)) { "the router did not start" }
        Thread.sleep(SPLASH_SHOT_MS)
        instrumentation.runOnMainSync { held.recreate() }
        Thread.sleep(SHORT_MS)
        gate.countDown()
        assertNotNull("Home did not open after the recreate", home.wait(LONG_MS))
        assertNull("the paste screen opened on an enrolled phone", enrol.wait(SHORT_MS))
        assertEquals("Home opened more than once", 1, home.hits)
    }

    @Test
    fun backFromHomeLeavesTheAppAndDoesNotRouteAgain() {
        RouterTestHome.name = ShellActivity::class.java.name
        val enrol = monitor(EnrollActivity::class.java.name)
        val home = monitor(ShellActivity::class.java.name)
        tapIcon(Stores(enrolled = { true }))
        val screen = checkNotNull(home.wait(LONG_MS)) { "Home did not open" }
        val end = System.currentTimeMillis() + LONG_MS
        while (!screen.hasWindowFocus() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        val again = monitor(RouterActivity::class.java.name)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        val gone = System.currentTimeMillis() + LONG_MS
        while (!screen.isFinishing && System.currentTimeMillis() < gone) Thread.sleep(POLL_MS)
        assertTrue("Back did not close Home", screen.isFinishing)
        assertNull("Back started the router again", again.wait(SHORT_MS))
        assertNull("the paste screen opened after Back", enrol.wait(SHORT_MS))
    }

    private companion object {
        const val LONG_MS = 10_000L
        const val SHORT_MS = 1_500L
        const val POLL_MS = 100L
        const val SPLASH_SHOT_MS = 400L
        const val SETTLE_MS = 1_000L
        const val UNFREEZE_ROTATION = -2 // UiAutomation.ROTATION_UNFREEZE: the rotation follows the sensor again
    }
}
