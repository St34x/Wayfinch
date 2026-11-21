// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.FakeGlassesText.Kind
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.service.GlassesReconnect
import app.hudcompanion.service.GlassesWishStore
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.LinkServiceKit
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T1.372 on a device: the real "Forget glasses" button ends the link, the wish and the saved pin, and says so. */
class ForgetGlassesInstrumentedTest {
    private class Link : ProtoLink {
        override val state: StateFlow<LinkStatus> = MutableStateFlow(LinkStatus(connected = true))
        override val messages: Flow<MsgOutBody> = Channel<MsgOutBody>().receiveAsFlow()
        override val refusals: Flow<LaneRefusal> = Channel<LaneRefusal>().receiveAsFlow()

        override fun start() = Unit

        override fun stop() = Unit

        override fun send(text: String): String? = null
    }

    private class Wish : GlassesWishStore {
        @Volatile override var wanted = false
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val adapters = mutableListOf<FakeGlassesText>()
    private val wish = Wish()
    private lateinit var glasses: ProtoGlasses

    @After
    fun tearDown() {
        LinkServiceKit.stop()
        ProtoProcess.install(null)
        scope.cancel()
    }

    private fun open(): PrototypeActivity {
        val policy = GlassesReconnect(System::currentTimeMillis, ScopeTimer(scope), wish) { glasses.attempt() }
        glasses = ProtoGlasses({ FakeGlassesText().also { adapters += it } }, scope, policy)
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        ProtoProcess.install(ProtoController(Link(), glasses, dispatchers))
        LinkService.startLink(target)
        val intent = Intent(target, PrototypeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return instrumentation.startActivitySync(intent) as PrototypeActivity
    }

    private fun views(root: View): List<View> {
        val group = root as? ViewGroup ?: return listOf(root)
        return listOf(root) + (0 until group.childCount).flatMap { views(group.getChildAt(it)) }
    }

    private fun texts(activity: PrototypeActivity): List<String> {
        var found = emptyList<String>()
        instrumentation.runOnMainSync {
            found = views(activity.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        }
        return found
    }

    private fun tap(
        activity: PrototypeActivity,
        label: Int,
    ) {
        instrumentation.runOnMainSync {
            val text = target.getString(label)
            val buttons = views(activity.window.decorView).filterIsInstance<Button>()
            buttons.first { it.text.toString() == text }.performClick()
        }
    }

    private fun await(
        what: String,
        condition: () -> Boolean,
    ) {
        repeat(WAIT_TRIES) { if (!condition()) Thread.sleep(POLL_MS) }
        assertTrue("timed out: $what", condition())
    }

    private fun connect() {
        instrumentation.runOnMainSync { ProtoProcess.controller(target).connectGlasses() }
        await("adapter connects") { adapters.lastOrNull()?.calls?.any { it.kind == Kind.CONNECT } == true }
        assertTrue(wish.wanted)
    }

    private fun assertNoneSaved(
        activity: PrototypeActivity,
        old: FakeGlassesText?,
    ) {
        val none = target.getString(R.string.proto_glasses_forgotten)
        await("the screen says none is saved") { none in texts(activity) }
        old?.let {
            assertTrue("pin dropped", Kind.FORGET in it.calls.map { c -> c.kind })
            assertTrue("link closed", Kind.RELEASE in it.calls.map { c -> c.kind })
        }
        assertFalse("wish cleared", wish.wanted)
        assertEquals(GlassesTextState.DISCONNECTED, glasses.state.value)
    }

    private fun forgetAndCheck(
        activity: PrototypeActivity,
        old: FakeGlassesText?,
    ) {
        tap(activity, R.string.proto_forget_glasses)
        assertNoneSaved(activity, old)
    }

    @Test
    fun forgetWhileConnectedClosesTheLinkAndSaysNoneIsSaved() {
        val activity = open()
        try {
            connect()
            val old = adapters.last()
            instrumentation.runOnMainSync { old.setState(GlassesTextState.CONNECTED) }
            await("connected shown") { "Glasses: CONNECTED" in texts(activity) }
            forgetAndCheck(activity, old)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun forgetWhileConnectingClosesTheAttempt() {
        val activity = open()
        try {
            connect()
            val old = adapters.last()
            instrumentation.runOnMainSync { old.setState(GlassesTextState.CONNECTING) }
            await("connecting shown") { "Glasses: CONNECTING" in texts(activity) }
            forgetAndCheck(activity, old)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun forgetWhileDisconnectedStillDropsThePinAndSaysNoneIsSaved() {
        val activity = open()
        try {
            forgetAndCheck(activity, null)
            assertEquals("only the pin: " + adapters.map { a -> a.calls.map { it.kind } }, 1, adapters.size)
            assertEquals(listOf(Kind.FORGET), adapters.single().calls.map { it.kind })
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun connectAfterForgetScansFreshOnANewAdapterAndTheNoneLineGoes() {
        val activity = open()
        try {
            connect()
            val old = adapters.last()
            instrumentation.runOnMainSync { old.setState(GlassesTextState.CONNECTED) }
            forgetAndCheck(activity, old)
            val none = target.getString(R.string.proto_glasses_forgotten)
            instrumentation.runOnMainSync { ProtoProcess.controller(target).connectGlasses() }
            await("a new adapter connects") { adapters.size == 2 && Kind.CONNECT in adapters[1].calls.map { it.kind } }
            await("the none line is gone") { none !in texts(activity) }
            assertEquals("the old adapter is not asked again", 1, old.calls.count { it.kind == Kind.CONNECT })
            assertTrue(wish.wanted)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private companion object {
        const val WAIT_TRIES = 100
        const val POLL_MS = 50L
    }
}
