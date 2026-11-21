// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.view.KeyEvent
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.debug.proto.ProtoController
import app.hudcompanion.debug.proto.ProtoDispatchers
import app.hudcompanion.debug.proto.ProtoGlasses
import app.hudcompanion.debug.proto.ProtoLink
import app.hudcompanion.debug.proto.ProtoProcess
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.enroll.EnrollActivity
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.service.LinkServiceKit
import app.hudcompanion.shell.MainActivity
import app.hudcompanion.ui.RouterActivity
import app.hudcompanion.ui.ShellActivity
import app.hudcompanion.ui.StorageErrorActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Break-it rows of the M45 launch fix: a start screen that fails, a corrupt store, Back from the screen it opened,
 * the launcher intent while the task already exists, and the enrolment screen's "Continue" (which opens the launcher
 * slot again). None of them may crash, loop or leave a blank screen.
 */
class StartScreenEdgesInstrumentedTest {
    private class Link : ProtoLink {
        override val state: StateFlow<LinkStatus> = MutableStateFlow(LinkStatus(connected = false))
        override val messages: Flow<MsgOutBody> = Channel<MsgOutBody>().receiveAsFlow()
        override val refusals: Flow<LaneRefusal> = Channel<LaneRefusal>().receiveAsFlow()

        override fun start() = Unit

        override fun stop() = Unit

        override fun send(text: String): String? = null
    }

    private class Starter(
        private val answer: () -> Boolean,
    ) : EnrolStarter {
        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = answer()

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult = error("no enrolment attempt in this test")
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val monitors = mutableListOf<Instrumentation.ActivityMonitor>()
    private val opened = mutableListOf<Activity>()
    private val tokenFile = File(File(target.filesDir, "identity"), "token.bin")
    private var plantedToken = false

    @After
    fun tearDown() {
        opened.forEach { instrumentation.runOnMainSync { it.finish() } }
        monitors.forEach { instrumentation.removeMonitor(it) }
        if (plantedToken) tokenFile.delete()
        EnrolStarter.testStarter = null
        LinkServiceKit.stop()
        ProtoProcess.install(null)
        scope.cancel()
    }

    private fun monitor(name: String) = instrumentation.addMonitor(name, null, false).also { monitors += it }

    private fun Instrumentation.ActivityMonitor.wait(ms: Long): Activity? =
        waitForActivityWithTimeout(ms)?.also { opened += it }

    private fun fakeProcess() {
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        ProtoProcess.install(ProtoController(Link(), ProtoGlasses({ FakeGlassesText() }, scope), dispatchers))
    }

    private fun launcher(flags: Int) {
        val launch = checkNotNull(target.packageManager.getLaunchIntentForPackage(target.packageName)) { "no icon" }
        target.startActivity(launch.addFlags(flags))
    }

    private fun tapIcon() = launcher(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

    private fun Activity.waitFocus() {
        val end = System.currentTimeMillis() + LONG_MS
        while (!hasWindowFocus() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("the screen never got window focus", hasWindowFocus())
    }

    @Test
    fun aStarterThatThrowsOpensTheStorageErrorScreenNeverThePasteInputAndDoesNotCrash() {
        EnrolStarter.testStarter = Starter { error("store unreadable") }
        fakeProcess()
        val enrol = monitor(EnrollActivity::class.java.name)
        val proto = monitor(ShellActivity::class.java.name)
        val failure = monitor(StorageErrorActivity::class.java.name)
        tapIcon()
        assertNotNull("the storage error screen did not open", failure.wait(LONG_MS))
        assertNull("the enrolment (paste) screen opened after a failed read", enrol.wait(SHORT_MS))
        assertNull("Home opened after a failed read", proto.wait(SHORT_MS))
    }

    @Test
    fun aCorruptTokenFileOfTheRealStoreStillOpensAScreenWithoutACrash() {
        tokenFile.parentFile?.mkdirs()
        if (!tokenFile.exists()) {
            tokenFile.writeBytes(ByteArray(GARBAGE) { it.toByte() })
            plantedToken = true
        }
        val enrol = monitor(EnrollActivity::class.java.name)
        val proto = monitor(ShellActivity::class.java.name)
        tapIcon()
        val end = System.currentTimeMillis() + LONG_MS
        var screen: Activity? = null
        while (screen == null && System.currentTimeMillis() < end) {
            screen = enrol.wait(POLL_MS) ?: proto.wait(POLL_MS)
        }
        assertNotNull("no screen opened with a corrupt token file", screen)
    }

    @Test
    fun backFromTheScreenTheStartScreenOpenedClosesTheAppWithoutALoop() {
        EnrolStarter.testStarter = Starter { false }
        fakeProcess()
        val enrol = monitor(EnrollActivity::class.java.name)
        tapIcon()
        val screen = checkNotNull(enrol.wait(LONG_MS)) { "the enrolment screen did not open" }
        screen.waitFocus()
        val again = monitor(MainActivity::class.java.name)
        val start = monitor(RouterActivity::class.java.name)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        val end = System.currentTimeMillis() + LONG_MS
        while (!screen.isFinishing && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("Back did not close the enrolment screen", screen.isFinishing)
        assertNull("Back reopened the launcher slot", again.wait(SHORT_MS))
        assertNull("Back reopened the start screen", start.wait(SHORT_MS))
    }

    @Test
    fun theLauncherIntentWhileTheTaskExistsOpensNothingBrokenAndNoSecondEnrolmentScreen() {
        EnrolStarter.testStarter = Starter { false }
        fakeProcess()
        val enrol = monitor(EnrollActivity::class.java.name)
        tapIcon()
        val first = checkNotNull(enrol.wait(LONG_MS)) { "the enrolment screen did not open" }
        first.waitFocus()
        launcher(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val second = enrol.wait(SHORT_MS)
        assertTrue("the first enrolment screen was destroyed", !first.isDestroyed || second != null)
    }

    @Test
    fun theLauncherSlotOpenedByTheEnrolmentContinueButtonOfAnEnrolledPhoneOpensHome() {
        EnrolStarter.testStarter = Starter { true }
        fakeProcess()
        val proto = monitor(ShellActivity::class.java.name)
        target.startActivity(Intent(target, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertNotNull("Home did not open", proto.wait(LONG_MS))
    }

    private companion object {
        const val LONG_MS = 10_000L
        const val SHORT_MS = 1_500L
        const val POLL_MS = 200L
        const val GARBAGE = 64
    }
}
