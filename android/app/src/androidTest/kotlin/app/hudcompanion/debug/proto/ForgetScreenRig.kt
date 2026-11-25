// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.FakeGlassesText.Kind
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.service.GlassesReconnect
import app.hudcompanion.service.GlassesWish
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
import org.junit.Assert.assertTrue

/**
 * T1.372 QA rig on a device: the real prototype screen over a real [ProtoController], a [ProtoGlasses] with fake
 * adapters and the real reconnect timer and the REAL stored wish ([GlassesWish], the file a restart reads). Each
 * [start] is one "process": a new scope, a new policy and new fake adapters over the same stored wish.
 */
internal class ForgetScreenRig {
    private class Link : ProtoLink {
        override val state: StateFlow<LinkStatus> = MutableStateFlow(LinkStatus(connected = true))
        override val messages: Flow<MsgOutBody> = Channel<MsgOutBody>().receiveAsFlow()
        override val refusals: Flow<LaneRefusal> = Channel<LaneRefusal>().receiveAsFlow()

        override fun start() = Unit

        override fun stop() = Unit

        override fun send(text: String): String? = null
    }

    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val target = instrumentation.targetContext
    val adapters = mutableListOf<FakeGlassesText>()
    lateinit var glasses: ProtoGlasses
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun storedWish(): Boolean = GlassesWish(target).wanted

    fun clearWish() {
        GlassesWish(target).wanted = false
    }

    /** A new process: the wish file stays, everything else is new. Returns the opened prototype screen. */
    fun start(): PrototypeActivity {
        val policy =
            GlassesReconnect(System::currentTimeMillis, ScopeTimer(scope), GlassesWish(target)) { glasses.attempt() }
        glasses = ProtoGlasses({ FakeGlassesText().also { adapters += it } }, scope, policy)
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        ProtoProcess.install(ProtoController(Link(), glasses, dispatchers).also { it.replyPage = { true } })
        LinkService.startLink(target)
        val intent = Intent(target, PrototypeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return instrumentation.startActivitySync(intent) as PrototypeActivity
    }

    /** The process dies: its scope (timer, collectors) ends, its adapters are not asked anything more. */
    fun kill(activity: PrototypeActivity) {
        instrumentation.runOnMainSync { activity.finish() }
        LinkServiceKit.stop()
        ProtoProcess.install(null)
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    }

    private fun views(root: View): List<View> {
        val group = root as? ViewGroup ?: return listOf(root)
        return listOf(root) + (0 until group.childCount).flatMap { views(group.getChildAt(it)) }
    }

    fun texts(activity: PrototypeActivity): List<String> {
        var found = emptyList<String>()
        instrumentation.runOnMainSync {
            found = views(activity.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        }
        return found
    }

    fun tap(
        activity: PrototypeActivity,
        label: Int,
        times: Int = 1,
    ) {
        instrumentation.runOnMainSync {
            val text = target.getString(label)
            val buttons = views(activity.window.decorView).filterIsInstance<Button>()
            val button = buttons.first { it.text.toString() == text }
            repeat(times) { button.performClick() }
        }
    }

    fun await(
        what: String,
        timeoutMs: Long = DEFAULT_WAIT_MS,
        condition: () -> Boolean,
    ) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("timed out after $timeoutMs ms: $what", condition())
    }

    fun connects(): Int = adapters.sumOf { a -> a.calls.count { it.kind == Kind.CONNECT } }

    fun frames(): Int = adapters.sumOf { a -> a.calls.count { it.kind == Kind.SHOW_TEXT || it.kind == Kind.CLEAR } }

    private companion object {
        const val DEFAULT_WAIT_MS = 5_000L
        const val POLL_MS = 25L
    }
}
