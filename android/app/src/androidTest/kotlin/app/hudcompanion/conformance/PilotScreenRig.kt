// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conformance

import android.app.Activity
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.debug.AboutActivity
import app.hudcompanion.debug.LinkSettingsActivity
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
import app.hudcompanion.service.LinkWish
import app.hudcompanion.shell.ScreenCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Before

/**
 * The fixtures of the pilot-screen conformance tests: a fake link under the real [ProtoController], a starter that
 * answers enrolled or not, the screenshot switch, and the opening of one pilot activity at the current viewport.
 */
@Suppress("UnnecessaryAbstractClass") // reason: the JUnit @Before/@After fixtures are inherited by the test classes
abstract class PilotScreenRig {
    private class Link : ProtoLink {
        override val state: StateFlow<LinkStatus> = MutableStateFlow(LinkStatus(connected = true))
        override val messages: Flow<MsgOutBody> = emptyFlow()
        override val refusals: Flow<LaneRefusal> = emptyFlow()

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

    protected val instrumentation = InstrumentationRegistry.getInstrumentation()
    protected val target = instrumentation.targetContext
    protected val harness = ScreenConformance()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var open: Activity? = null

    @Before
    fun allowShots() {
        ScreenCapture.setAllowed(target, true) // evidence only: the screens apply FLAG_SECURE otherwise
        LinkWish(target).wanted = false
    }

    @After
    fun closeScreen() {
        close()
        LinkServiceKit.stop()
        EnrolStarter.testStarter = null
        ProtoProcess.install(null)
        ScreenCapture.setAllowed(target, false)
        scope.cancel()
    }

    protected fun close() {
        open?.let { screen -> instrumentation.runOnMainSync { screen.finish() } }
        open = null
    }

    /** Opens [screen] on a phone that is enrolled or not, and returns it. */
    protected fun open(
        screen: Class<out Activity>,
        enrolled: Boolean,
    ): Activity {
        EnrolStarter.testStarter = Starter(enrolled)
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        ProtoProcess.install(ProtoController(Link(), ProtoGlasses({ FakeGlassesText() }, scope), dispatchers))
        val intent = Intent(target, screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return instrumentation.startActivitySync(intent).also {
            open = it
            Thread.sleep(OPEN_MS) // the enrolment screen and Settings read their state off the main thread
        }
    }

    /** Opens the four pilot screens in turn at [viewport] and returns one report each. */
    protected fun reports(
        display: DisplayRig,
        viewport: Viewport,
    ): Map<String, Report> {
        display.apply(viewport)
        return PILOT.mapValues { (name, screen) ->
            val shown = open(screen.first, screen.second)
            val onLogcat = viewport == Viewport.SMALL_200
            harness.inspect(shown, name, viewport, logcat = onLogcat).also { close() }
        }
    }

    private companion object {
        const val OPEN_MS = 700L
        val PILOT: Map<String, Pair<Class<out Activity>, Boolean>> =
            linkedMapOf(
                "settings" to (LinkSettingsActivity::class.java to true),
                "about" to (AboutActivity::class.java to true),
                "enrol" to (EnrollActivity::class.java to false),
            )
    }
}
