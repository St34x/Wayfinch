// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.R
import app.hudcompanion.glasses.text.FakeGlassesText.Kind
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.service.LinkService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T1.372 QA, the operator's view on api36: tap "Forget glasses" and watch the screen line, the glasses and the clock.
 * The adapters are fakes (no radio on the emulator); the screen, the controller, the policy, the timer and the stored
 * wish are the real ones.
 */
class ForgetGlassesUserPathInstrumentedTest {
    private val rig = ForgetScreenRig()
    private var activity: PrototypeActivity? = null

    @After
    fun tearDown() {
        activity?.let { rig.kill(it) }
        rig.clearWish()
    }

    private fun connectedScreen(): PrototypeActivity {
        rig.clearWish()
        val screen = rig.start().also { activity = it }
        rig.instrumentation.runOnMainSync { ProtoProcess.controller(rig.target).connectGlasses() }
        rig.await("adapter connects") { rig.connects() == 1 }
        rig.instrumentation.runOnMainSync { rig.adapters.last().setState(GlassesTextState.CONNECTED) }
        rig.await("connected shown") { "Glasses: CONNECTED" in rig.texts(screen) }
        assertTrue(rig.storedWish())
        return screen
    }

    private fun none() = rig.target.getString(R.string.proto_glasses_forgotten)

    @Test
    fun tapForgetWhileConnectedDisconnectsWithin2sAndChangesTheLine() {
        val screen = connectedScreen()
        val old = rig.adapters.last()
        val tapped = System.currentTimeMillis()
        rig.tap(screen, R.string.proto_forget_glasses)
        rig.await("the line says none saved", timeoutMs = WITHIN_MS) { none() in rig.texts(screen) }
        val took = System.currentTimeMillis() - tapped
        assertTrue("the link took $took ms", took <= WITHIN_MS)
        assertFalse("CONNECTED still shown", "Glasses: CONNECTED" in rig.texts(screen))
        assertEquals(listOf(Kind.CONNECT, Kind.FORGET, Kind.RELEASE), old.calls.map { it.kind })
        rig.instrumentation.runOnMainSync {
            rig.glasses.show("an answer after the forget")
            rig.glasses.clear()
        }
        assertEquals("a frame went to the glasses after the forget", 0, rig.frames())
        assertFalse(rig.storedWish())
    }

    @Test
    fun noReconnectFor130SecondsAfterForget() {
        val screen = connectedScreen()
        rig.tap(screen, R.string.proto_forget_glasses)
        rig.await("none saved") { none() in rig.texts(screen) }
        repeat(CHUNKS) {
            Thread.sleep(CHUNK_MS)
            assertEquals("a connect attempt after the forget", 1, rig.connects())
        }
        assertTrue(none() in rig.texts(screen))
    }

    @Test
    fun restartAfterForgetDoesNotReconnectAndTheWishFileStaysOff() {
        val screen = connectedScreen()
        rig.tap(screen, R.string.proto_forget_glasses)
        rig.await("none saved") { none() in rig.texts(screen) }
        rig.kill(screen)
        val before = rig.adapters.size
        val again = rig.start().also { activity = it } // a new process over the stored wish
        Thread.sleep(SETTLE_MS)
        assertEquals("the restarted process connected", 1, rig.connects())
        assertEquals(before, rig.adapters.size)
        assertFalse(rig.storedWish())
        assertTrue("Glasses: DISCONNECTED" in rig.texts(again) || none() in rig.texts(again))
    }

    @Test
    fun connectAfterForgetScansFreshAndShowsTextOnTheNewAdapter() {
        val screen = connectedScreen()
        rig.tap(screen, R.string.proto_forget_glasses)
        rig.await("none saved") { none() in rig.texts(screen) }
        // the button asks for permissions first: Connect goes through the controller, as the permission result does
        rig.instrumentation.runOnMainSync { ProtoProcess.controller(rig.target).connectGlasses() }
        rig.await("a new adapter connects") { rig.adapters.size == 2 && rig.connects() == 2 }
        rig.instrumentation.runOnMainSync { rig.adapters.last().setState(GlassesTextState.CONNECTED) }
        rig.await("connected shown again") { "Glasses: CONNECTED" in rig.texts(screen) }
        assertFalse(none() in rig.texts(screen))
        rig.instrumentation.runOnMainSync { rig.glasses.show("hello") }
        assertEquals(1, rig.adapters[1].calls.count { it.kind == Kind.SHOW_TEXT })
        assertEquals(0, rig.adapters[0].calls.count { it.kind == Kind.SHOW_TEXT })
    }

    @Test
    fun forgetDuringConnectingAndDoubleTapLeaveOneIdleAdapterAndNoRetry() {
        rig.clearWish()
        val screen = rig.start().also { activity = it }
        rig.instrumentation.runOnMainSync { ProtoProcess.controller(rig.target).connectGlasses() }
        rig.await("adapter connects") { rig.connects() == 1 }
        rig.instrumentation.runOnMainSync { rig.adapters.last().setState(GlassesTextState.CONNECTING) }
        rig.await("connecting shown") { "Glasses: CONNECTING" in rig.texts(screen) }
        rig.tap(screen, R.string.proto_forget_glasses, times = 2)
        rig.await("none saved") { none() in rig.texts(screen) }
        rig.instrumentation.runOnMainSync { rig.adapters.first().setState(GlassesTextState.CONNECTED) } // late result
        Thread.sleep(SETTLE_MS)
        assertTrue(none() in rig.texts(screen))
        rig.adapters.dropLast(1).forEach { assertEquals(1, it.calls.count { c -> c.kind == Kind.RELEASE }) }
        assertEquals(1, rig.connects())
        assertEquals(0, rig.frames())
    }

    @Test
    fun forgetThenStopLinkThenStartLinkKeepsTheGlassesForgotten() {
        val screen = connectedScreen()
        rig.tap(screen, R.string.proto_forget_glasses)
        rig.await("none saved") { none() in rig.texts(screen) }
        rig.instrumentation.runOnMainSync { ProtoProcess.controller(rig.target).close() } // Stop link
        LinkService.stop(rig.target)
        Thread.sleep(SETTLE_MS)
        rig.instrumentation.runOnMainSync { ProtoProcess.controller(rig.target).open { } } // Start link
        LinkService.startLink(rig.target)
        Thread.sleep(SETTLE_MS)
        assertEquals("the link start reconnected forgotten glasses", 1, rig.connects())
        assertFalse(rig.storedWish())
        assertTrue(none() in rig.texts(screen))
    }

    private companion object {
        const val CHUNKS = 13
        const val WITHIN_MS = 2_000L
        const val CHUNK_MS = 10_000L
        const val SETTLE_MS = 3_000L
    }
}
