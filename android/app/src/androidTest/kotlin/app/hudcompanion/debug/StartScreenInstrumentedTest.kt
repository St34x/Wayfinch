// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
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
import app.hudcompanion.ui.ShellActivity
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * M45 launch fix: in a debug or prototype build the launcher icon opens a screen instead of closing at once (the pilot
 * APK 2973 went straight back to the launcher). Not enrolled: the enrolment screen (its paste input, no link);
 * enrolled: Home (the shell since T1.383a). The enrolled answer comes from the enrolment screen's own test hook.
 */
class StartScreenInstrumentedTest {
    private class Link : ProtoLink {
        override val state: StateFlow<LinkStatus> = MutableStateFlow(LinkStatus(connected = false))
        override val messages: Flow<MsgOutBody> = Channel<MsgOutBody>().receiveAsFlow()
        override val refusals: Flow<LaneRefusal> = Channel<LaneRefusal>().receiveAsFlow()

        override fun start() = Unit

        override fun stop() = Unit

        override fun send(text: String): String? = null
    }

    private class Starter(
        private val phoneEnrolled: Boolean,
    ) : EnrolStarter {
        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = phoneEnrolled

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

    @After
    fun tearDown() {
        opened.forEach { instrumentation.runOnMainSync { it.finish() } }
        monitors.forEach { instrumentation.removeMonitor(it) }
        EnrolStarter.testStarter = null
        LinkServiceKit.stop()
        ProtoProcess.install(null)
        scope.cancel()
    }

    private fun monitor(name: String) = instrumentation.addMonitor(name, null, false).also { monitors += it }

    private fun Instrumentation.ActivityMonitor.wait(ms: Long): Activity? =
        waitForActivityWithTimeout(ms)?.also { opened += it }

    /** Starts the launcher intent of the installed app as the launcher does (a new task). */
    private fun tapIcon(phoneEnrolled: Boolean) {
        EnrolStarter.testStarter = Starter(phoneEnrolled)
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        ProtoProcess.install(ProtoController(Link(), ProtoGlasses({ FakeGlassesText() }, scope), dispatchers))
        val launch = checkNotNull(target.packageManager.getLaunchIntentForPackage(target.packageName)) { "no icon" }
        assertEquals(MainActivity::class.java.name, launch.component?.className)
        target.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    @Test
    fun theIconOfAPhoneNotEnrolledOpensTheEnrolmentScreenWithoutALink() {
        val enrol = monitor(EnrollActivity::class.java.name)
        val proto = monitor(ShellActivity::class.java.name)
        tapIcon(phoneEnrolled = false)
        val screen = checkNotNull(enrol.wait(LONG_MS)) { "the enrolment screen did not open" }
        assertNull("the enrolment screen got a link", screen.intent.data)
        assertNull("Home opened before enrolment", proto.wait(SHORT_MS))
    }

    @Test
    fun theIconOfAnEnrolledPhoneOpensHome() {
        val enrol = monitor(EnrollActivity::class.java.name)
        val proto = monitor(ShellActivity::class.java.name)
        tapIcon(phoneEnrolled = true)
        assertNotNull("Home did not open", proto.wait(LONG_MS))
        assertNull("the enrolment screen opened on an enrolled phone", enrol.wait(SHORT_MS))
    }

    private companion object {
        const val LONG_MS = 10_000L
        const val SHORT_MS = 1_500L
    }
}
