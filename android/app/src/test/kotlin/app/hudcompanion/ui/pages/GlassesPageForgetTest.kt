// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.glasses.text.FakeGlassesText.Kind
import app.hudcompanion.glasses.text.GlassesTextState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.386a, PS-42 and PS-51 on the real controller over fake adapters: Disconnect and Cancel keep the pin, asking to
 * Forget changes nothing, Cancel of the dialog changes nothing (UX-DEV-31), Forget drops the pin and the page then
 * reads "No glasses paired" with Pair (UX-DEV-32), a refused delete shows the failure and keeps the card (UX-DEV-33).
 */
class GlassesPageForgetTest {
    private val rig = GlassesRig()

    @AfterEach
    fun close() = rig.close()

    private fun connected() {
        GlassesAction.CONNECT.perform(rig.glasses)
        rig.live().setState(GlassesTextState.CONNECTING)
        rig.live().setState(GlassesTextState.CONNECTED)
    }

    private fun page(forgetFailed: Boolean = false) =
        glassesPageModel(
            pageFacts(pin = rig.glasses.pinStored, wish = rig.wish.wanted, driver = rig.glasses.state.value),
            forgetFailed,
        )

    @Test
    fun `reading the stored pin builds no adapter and follows the store`() {
        assertTrue(rig.glasses.pinStored)
        assertEquals(0, rig.adapters.size, "the pin is read from the store, not through an adapter")
        assertEquals(GlassesTextState.DISCONNECTED, rig.glasses.state.value)
        val none = GlassesRig(pinned = false)
        try {
            assertFalse(none.glasses.pinStored)
            assertEquals(0, none.adapters.size)
        } finally {
            none.close()
        }
    }

    @Test
    fun `Connect asks the adapter once and sets the wish`() {
        GlassesAction.CONNECT.perform(rig.glasses)
        assertEquals(listOf(Kind.CONNECT), rig.calls(rig.live()))
        assertTrue(rig.wish.wanted)
    }

    @Test
    fun `Disconnect ends the link and the wish but keeps the pin`() {
        connected()
        val old = rig.live()
        GlassesAction.DISCONNECT.perform(rig.glasses)
        assertEquals(listOf(Kind.CONNECT, Kind.RELEASE), rig.calls(old), "released, never forgotten")
        assertFalse(Kind.FORGET in rig.calls(old))
        assertTrue(rig.pin, "the pin is still stored")
        assertTrue(rig.glasses.pinStored)
        assertFalse(rig.wish.wanted, "the wish is off, nothing reconnects by itself")
        assertEquals(GlassesTextState.DISCONNECTED, rig.glasses.state.value)
        val shown = page()
        assertEquals(GlassesAction.CONNECT, shown.primary?.action, "paired and idle: Connect (G9)")
        assertTrue(shown.forgetShown, "the Forget card is still there")
        assertEquals(R.string.app_glasses_name_g2, shown.name)
    }

    @Test
    fun `Cancel while connecting keeps the pin and builds a fresh idle adapter`() {
        GlassesAction.CONNECT.perform(rig.glasses)
        rig.live().setState(GlassesTextState.CONNECTING)
        val old = rig.live()
        GlassesAction.CANCEL.perform(rig.glasses)
        assertTrue(Kind.RELEASE in rig.calls(old))
        assertFalse(Kind.FORGET in rig.calls(old))
        assertTrue(rig.pin)
        assertEquals(2, rig.adapters.size)
        assertFalse(rig.wish.wanted)
    }

    @Test
    fun `asking to forget changes nothing and Cancel of the dialog changes nothing`() {
        connected()
        val flow = ForgetFlow(rig.glasses)
        flow.ask()
        assertTrue(flow.open)
        assertEquals(listOf(Kind.CONNECT), rig.calls(rig.live()), "the dialog alone touched no adapter")
        assertTrue(rig.pin)
        flow.cancel()
        assertFalse(flow.open)
        assertFalse(flow.failed)
        assertEquals(listOf(Kind.CONNECT), rig.calls(rig.live()), "Cancel touched no adapter")
        assertTrue(rig.pin, "the pin is stored")
        assertTrue(rig.wish.wanted, "the wish is on")
        assertEquals(GlassesTextState.CONNECTED, rig.glasses.state.value, "the glasses are still connected")
        assertEquals(1, rig.adapters.size)
    }

    @Test
    fun `Forget in the dialog drops the pin and the wish and the page reads No glasses paired with Pair`() {
        connected()
        val old = rig.live()
        val flow = ForgetFlow(rig.glasses)
        flow.ask()
        assertTrue(flow.confirm())
        assertFalse(flow.open)
        assertFalse(flow.failed)
        assertTrue(Kind.FORGET in rig.calls(old))
        assertFalse(rig.pin)
        assertFalse(rig.wish.wanted)
        val shown = page(flow.failed)
        assertEquals(R.string.app_glasses_none, shown.name, "No glasses paired")
        assertEquals(GlassesAction.PAIR, shown.primary?.action, "Pair glasses")
        assertFalse(shown.forgetShown, "no pin: no Forget card")
        assertEquals(GlassesTextState.DISCONNECTED, rig.glasses.state.value)
    }

    @Test
    fun `a Forget the store refuses shows the failure line and keeps the Forget card`() {
        val refusing = GlassesRig(forgetTakes = false)
        try {
            val flow = ForgetFlow(refusing.glasses)
            flow.ask()
            assertFalse(flow.confirm())
            assertTrue(flow.failed)
            assertTrue(refusing.pin, "the pin may still be stored")
            val shown =
                glassesPageModel(
                    pageFacts(pin = refusing.glasses.pinStored, wish = false),
                    forgetFailed = flow.failed,
                )
            assertTrue(shown.forgetFailed)
            assertTrue(shown.forgetShown)
        } finally {
            refusing.close()
        }
    }
}
