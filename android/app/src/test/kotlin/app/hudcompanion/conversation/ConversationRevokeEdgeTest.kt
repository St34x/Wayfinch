// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.session.LinkSend
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean

/** `Revoked` against sends and answers in flight, repeated `Revoked`, re-attaching, and answers far past the cap. */
class ConversationRevokeEdgeTest {
    private val rig = EdgeRig()

    @AfterEach
    fun close() = rig.close()

    private fun revoke(on: FakeConversationLink = rig.link) {
        on.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.revoked }
    }

    @Test
    fun `a send that main ran before it saw Revoked is wiped with the rest`() {
        rig.up()
        val sent = AtomicBoolean()
        val ran = AtomicBoolean()
        rig.postMain {
            sent.set(rig.controller.send("in flight", available = true, via = rig.link))
            ran.set(true)
        }
        rig.await("the send ran on main") { ran.get() }
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.revoked }
        rig.settle()
        assertTrue(sent.get(), "the send went out first")
        assertEquals(emptyList<ConversationEntry>(), rig.entries)
        assertNull(rig.store.value.held)
        assertNull(rig.store.value.sentId)
        assertEquals(1, rig.revokedCalls.get())
    }

    @Test
    fun `a send that main runs after it saw Revoked is refused and the link is not asked`() {
        rig.up()
        val release = rig.blockMain()
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        val sent = AtomicBoolean(true)
        rig.postMain { sent.set(rig.controller.send("too late", available = true, via = rig.link)) }
        release()
        rig.settle()
        assertFalse(sent.get())
        assertEquals(emptyList<String>(), rig.link.attempts)
        assertEquals(emptyList<ConversationEntry>(), rig.entries)
    }

    @Test
    fun `an answer that main takes after Revoked is dropped and the owner is not told`() {
        rig.up()
        val release = rig.blockMain()
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        rig.link.answer("after")
        release()
        rig.await("revoked") { rig.controller.revoked }
        rig.settle()
        assertEquals(emptyList<String>(), rig.answers)
        assertEquals(emptyList<ConversationEntry>(), rig.entries)
    }

    @Test
    fun `an answer main took before Revoked reaches the owner and is then wiped from the list`() {
        rig.up()
        val release = rig.blockMain()
        rig.link.answer("before")
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        release()
        rig.await("revoked") { rig.controller.revoked }
        rig.settle()
        assertEquals(listOf("before"), rig.answers)
        assertEquals(emptyList<ConversationEntry>(), rig.entries)
        assertEquals(1, rig.revokedCalls.get())
    }

    @Test
    fun `Revoked seen again after another status is not a second revocation`() {
        rig.up()
        revoke()
        rig.link.status.value = LinkStatus(LinkState.NO_CONNECTION, started = true)
        rig.await("the other status") { rig.store.value.link.started }
        revoke()
        rig.link.status.value = LinkStatus(LinkState.REVOKED, started = true)
        rig.settle()
        assertEquals(1, rig.revokedCalls.get(), "the owner ends the session once")
        assertTrue(rig.store.value.revoked)
    }

    @Test
    fun `attaching the revoked link again changes nothing, it stays revoked with one collector`() {
        rig.up()
        revoke()
        rig.controller.attach(rig.link)
        rig.settle()
        assertTrue(rig.controller.revoked)
        assertEquals(1, rig.link.messageCollectors.get())
        assertFalse(rig.controller.send("again", available = true, via = rig.link))
    }

    @Test
    fun `a second identity works and is wiped by its own revocation, the owner told once per revocation`() {
        rig.up()
        rig.exchange("one", "one")
        revoke()
        val fresh = FakeConversationLink()
        rig.up(fresh)
        rig.await("not revoked") { !rig.controller.revoked }
        assertEquals(emptyList<ConversationEntry>(), rig.entries, "the new identity starts with an empty list")
        assertNull(rig.store.value.sentId)
        assertTrue(rig.controller.send("two", available = true, via = fresh))
        fresh.answer("two")
        rig.await("listed") { rig.entries.size == 2 }
        fresh.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked again") { rig.controller.revoked }
        assertEquals(emptyList<ConversationEntry>(), rig.entries)
        assertEquals(2, rig.revokedCalls.get())
    }

    @Test
    fun `answers many times longer than the protocol allows stay whole, all are kept and Revoked frees them`() {
        rig.up()
        val answers = (1..AFTER_CAP).map { "$it:" + "y".repeat(LONG_ANSWER) }
        answers.forEach { rig.link.answer(it) }
        rig.await("the last answer is listed") { rig.entries.lastOrNull()?.text == answers.last() }
        assertEquals(answers.map { ConversationEntry(it, false) }, rig.entries)
        assertEquals(answers, rig.answers.toList(), "the owner was given every answer whole")
        revoke()
        assertEquals(emptyList<ConversationEntry>(), rig.entries)
    }

    @Disabled("known gap: a send called off the main thread is not ordered with the Revoked clear")
    @Test
    fun `a send that is still inside the link when Revoked is taken must not list its question afterwards`() {
        rig.up()
        val racing =
            object : ConversationLink by rig.link {
                override fun send(text: String): String? {
                    val id = rig.link.send(text)
                    revoke()
                    return id
                }

                override fun sendTo(
                    text: String,
                    lane: String?,
                ): LinkSend = send(text)?.let { LinkSend.Sent(it) } ?: LinkSend.NotConnected
            }
        assertTrue(rig.controller.send("racing", available = true, via = racing))
        rig.settle()
        assertEquals(emptyList<ConversationEntry>(), rig.entries, "a question listed after Revoked outlives the wipe")
        assertNull(rig.store.value.held)
    }

    private companion object {
        const val AFTER_CAP = 60 // past the 50 the list used to keep
        const val LONG_ANSWER = 100_000
    }
}
