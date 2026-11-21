// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.FakeGlassesText.Kind
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.service.GlassesController
import app.hudcompanion.state.GlassesState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.386a fix round, PS-42 rows 1-2 on the real controller over fake adapters: a first pairing connect has no pin, so
 * it stays G0, yet the page shows the connecting bar and an outlined Cancel; Cancel ends it; and a controller built
 * without a pin answer reads "no pin" (the Home fixtures of the device tests must give one).
 */
class GlassesPagePairTest {
    private val rig = GlassesRig(pinned = false)

    @AfterEach
    fun close() = rig.close()

    private fun page() =
        glassesPageModel(
            pageFacts(pin = rig.glasses.pinStored, wish = rig.wish.wanted, driver = rig.glasses.state.value),
            forgetFailed = false,
        )

    private fun pairing() {
        GlassesAction.PAIR.perform(rig.glasses)
        rig.live().setState(GlassesTextState.CONNECTING)
    }

    @Test
    fun `before Pair the page offers Pair glasses without a bar`() {
        val idle = page()
        assertEquals(GlassesAction.PAIR, idle.primary?.action)
        assertTrue(idle.primary?.filled == true)
        assertFalse(idle.connecting)
        assertEquals(R.string.app_glasses_none, idle.name)
    }

    @Test
    fun `while a first pairing connects the page shows the bar and an outlined Cancel, still without a pin`() {
        pairing()
        val shown = page()
        assertEquals(GlassesState.G0_NOT_PAIRED, shown.state, "no pin: the state stays G0")
        assertTrue(shown.connecting, "the 4 dp bar")
        assertEquals(GlassesAction.CANCEL, shown.primary?.action, "Cancel, not Pair")
        assertFalse(shown.primary?.filled ?: true, "outlined")
        assertEquals(R.string.app_glasses_cancel, shown.primary?.label)
        assertFalse(shown.forgetShown, "no pin: no Forget card")
        assertNull(shown.caption)
    }

    @Test
    fun `Cancel of a first pairing releases the adapter, ends the wish and brings Pair back`() {
        pairing()
        val old = rig.live()
        val cancel = page().primary
        assertNotNull(cancel)
        cancel?.action?.perform(rig.glasses)
        assertTrue(Kind.RELEASE in rig.calls(old), "the connecting adapter is released")
        assertFalse(Kind.FORGET in rig.calls(old))
        assertFalse(rig.wish.wanted, "no retry after Cancel")
        assertEquals(2, rig.adapters.size, "a fresh idle adapter")
        assertEquals(listOf<Kind>(), rig.calls(rig.live()), "the fresh adapter was not asked to connect")
        assertEquals(GlassesTextState.DISCONNECTED, rig.glasses.state.value)
        val after = page()
        assertFalse(after.connecting)
        assertEquals(GlassesAction.PAIR, after.primary?.action)
        assertFalse(rig.glasses.pinStored)
    }

    @Test
    fun `a controller built without a pin answer reads no pin, so a Home fixture over it needs one`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            assertFalse(GlassesController({ FakeGlassesText() }, scope).pinStored, "the safe production default")
            assertTrue(GlassesController({ FakeGlassesText() }, scope, pinKept = { true }).pinStored)
        } finally {
            scope.cancel()
        }
    }
}
