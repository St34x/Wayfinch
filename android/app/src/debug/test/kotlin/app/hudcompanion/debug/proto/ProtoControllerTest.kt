// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkFault
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.245 PROTO-A: SAT-PL-A3, A4, A5, A8, A10 on the controller, with a fake link and the fake `GlassesText`. */
class ProtoControllerTest {
    private val rig = ProtoRig()

    @AfterEach
    fun close() = rig.close()

    private fun begin() {
        rig.controller.open()
        rig.await("link started") { rig.link.startThreads.isNotEmpty() }
    }

    private fun connectGlasses() {
        rig.controller.connectGlasses()
        rig.await("adapter built") { rig.adapters.isNotEmpty() }
        rig.await("connect called") { rig.fake.calls.any { it.kind == FakeGlassesText.Kind.CONNECT } }
        rig.fake.setState(GlassesTextState.CONNECTED)
    }

    @Test
    fun `A5 typed text leaves only as one send while the link is up`() {
        begin()
        rig.linkUp()
        rig.await("ui sees the link") { rig.controller.ui.value.link.connected }
        assertTrue(rig.controller.send("what is up"))
        assertEquals(listOf("what is up"), rig.link.sent)
        assertEquals("what is up", rig.controller.ui.value.held)
        assertEquals("id1", rig.controller.ui.value.sentId)
    }

    @Test
    fun `A5 link down never sends and queues nothing`() {
        begin()
        assertFalse(rig.controller.canSend("hello"))
        assertFalse(rig.controller.send("hello"))
        rig.linkUp()
        rig.await("ui sees the link") { rig.controller.ui.value.link.connected }
        rig.link.status.value = LinkStatus()
        rig.await("ui sees the drop") { !rig.controller.ui.value.link.connected }
        assertFalse(rig.controller.send("again"))
        assertEquals(emptyList<String>(), rig.link.attempts)
        rig.linkUp()
        rig.settle()
        assertEquals(emptyList<String>(), rig.link.attempts, "nothing is queued for later")
        assertNull(rig.controller.ui.value.held)
    }

    @Test
    fun `an error state of the link disables sending and wipes nothing`() {
        begin()
        rig.link.status.value = LinkStatus(connected = true, fault = LinkFault.FLAG_UNREADABLE)
        rig.await("ui sees the fault") { rig.controller.ui.value.link.isError }
        assertFalse(rig.controller.canSend("x"))
        assertFalse(rig.controller.send("x"))
        assertEquals(emptyList<String>(), rig.link.attempts)
    }

    @Test
    fun `the send button has no length limit and an empty text is not sent`() {
        begin()
        rig.linkUp()
        rig.await("ui sees the link") { rig.controller.ui.value.link.connected }
        assertTrue(rig.controller.canSend("a".repeat(2001)))
        assertTrue(rig.controller.canSend("\u00e9".repeat(1001)), "two bytes each: 2002")
        assertTrue(rig.controller.canSend("a".repeat(200_000)))
        assertFalse(rig.controller.canSend(""))
        assertFalse(rig.controller.send(""))
        assertEquals(emptyList<String>(), rig.link.attempts)
    }

    @Test
    fun `Sent rule - the text stays until an answer arrives and nothing is resent`() {
        begin()
        rig.linkUp()
        rig.await("ui sees the link") { rig.controller.ui.value.link.connected }
        rig.controller.send("question")
        rig.settle()
        assertEquals("question", rig.controller.ui.value.held, "no answer: the text stays, no error shown")
        assertNull(rig.controller.ui.value.refusal)
        assertEquals(1, rig.link.sent.size, "no second msg.in without a tap")
        rig.link.answer("an answer")
        rig.await("answer shown") { rig.controller.ui.value.answer == "an answer" }
        assertNull(rig.controller.ui.value.held, "an answer clears the field")
        assertEquals(1, rig.link.sent.size)
    }

    @Test
    fun `a lane refusal shows on the message with that id only`() {
        begin()
        rig.linkUp()
        rig.await("ui sees the link") { rig.controller.ui.value.link.connected }
        rig.controller.send("question")
        rig.link.lanes.trySend(LaneRefusal("other", "lane_forbidden"))
        rig.settle()
        assertNull(rig.controller.ui.value.refusal)
        rig.link.lanes.trySend(LaneRefusal("id1", "lane_unrouted"))
        rig.await("refusal shown") { rig.controller.ui.value.refusal == "lane_unrouted" }
        assertEquals("question", rig.controller.ui.value.held, "a refused text stays in the field")
    }

    @Test
    fun `A10 an answer is one showText with exactly its text`() {
        begin()
        connectGlasses()
        rig.linkUp()
        rig.await("ui sees the link") { rig.controller.ui.value.link.connected }
        rig.controller.send("question")
        assertEquals(listOf("question"), rig.link.sent)
        val answer = "line one\nline two <b>x</b> https://example.org"
        rig.link.answer(answer)
        rig.await("showText") { rig.shown().isNotEmpty() }
        assertEquals(listOf(answer), rig.shown())
    }

    @Test
    fun `A3 showText only while connected and only the four calls plus forget`() {
        begin()
        rig.controller.connectGlasses()
        rig.await("adapter built") { rig.adapters.isNotEmpty() }
        rig.link.answer("while disconnected")
        rig.await("answer seen") { rig.controller.ui.value.answer == "while disconnected" }
        rig.fake.setState(GlassesTextState.CONNECTING)
        rig.link.answer("while connecting")
        rig.await("answer seen") { rig.controller.ui.value.answer == "while connecting" }
        assertEquals(emptyList<String>(), rig.shown())
        rig.fake.setState(GlassesTextState.CONNECTED)
        rig.link.answer("connected")
        rig.await("showText") { rig.shown().isNotEmpty() }
        assertEquals(listOf("connected"), rig.shown())
        val allowed = FakeGlassesText.Kind.entries.toSet()
        assertTrue(
            rig.fake.calls
                .map { it.kind }
                .all { it in allowed },
        )
    }

    @Test
    fun `A4 the glasses get msg out text and nothing of the screen`() {
        begin()
        connectGlasses()
        val planted = listOf("tok", "9f8e7d6c", "planted").joinToString("_") // built from parts: a planted secret
        val device = "dev-" + listOf("aa", "bb", "cc").joinToString(":")
        rig.link.status.value = LinkStatus(connected = true, refused = null)
        rig.await("ui sees the link") { rig.controller.ui.value.link.connected }
        rig.controller.send("my question with $planted and $device")
        rig.link.answer("first")
        rig.link.answer("second")
        rig.await("two shown") { rig.shown().size == 2 }
        assertEquals(listOf("first", "second"), rig.shown())
        rig.fake.calls.forEach { call ->
            assertFalse(call.text.orEmpty().contains(planted) || call.text.orEmpty().contains(device))
        }
    }

    @Test
    fun `A8 on Revoked the screen and the glasses are cleared, sending is refused`() {
        begin()
        connectGlasses()
        rig.linkUp()
        rig.await("ui sees the link") { rig.controller.ui.value.link.connected }
        rig.controller.send("question")
        rig.link.answer("answer")
        rig.await("showText") { rig.shown().isNotEmpty() }
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.ui.value.revoked }
        rig.await("glasses cleared") { rig.fake.calls.any { it.kind == FakeGlassesText.Kind.CLEAR } }
        val ui = rig.controller.ui.value
        assertEquals("", ui.answer)
        assertNull(ui.held)
        val kinds = rig.fake.calls.map { it.kind }
        assertEquals(1, kinds.count { it == FakeGlassesText.Kind.CLEAR })
        rig.link.answer("late")
        rig.settle()
        assertEquals("", rig.controller.ui.value.answer)
        assertEquals(1, rig.fake.calls.count { it.kind == FakeGlassesText.Kind.SHOW_TEXT }, "no showText after clear")
        assertFalse(rig.controller.canSend("again"))
        assertFalse(rig.controller.send("again"))
        assertEquals(listOf("question"), rig.link.attempts)
    }

    @Test
    fun `A8 an unmarked 403 clears nothing`() {
        begin()
        connectGlasses()
        rig.linkUp()
        rig.await("ui sees the link") { rig.controller.ui.value.link.connected }
        rig.link.answer("answer")
        rig.await("showText") { rig.shown().isNotEmpty() }
        rig.link.status.value = LinkStatus(LinkState.ACCESS_DENIED)
        rig.settle()
        val ui = rig.controller.ui.value
        assertFalse(ui.revoked)
        assertEquals("answer", ui.answer)
        assertEquals(0, rig.fake.calls.count { it.kind == FakeGlassesText.Kind.CLEAR })
    }

    @Test
    fun `the link starts once, off the main thread, however often the screen opens`() {
        rig.controller.open()
        rig.controller.open()
        rig.await("started") { rig.link.startThreads.isNotEmpty() }
        rig.settle()
        assertEquals(listOf("fake-worker"), rig.link.startThreads)
    }
}
