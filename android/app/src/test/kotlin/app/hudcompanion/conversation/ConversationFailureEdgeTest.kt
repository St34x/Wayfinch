// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.coroutines.cancellation.CancellationException

/** Throwing owners, a link that is not the current one any more, and attaching from several threads. */
class ConversationFailureEdgeTest {
    private val rig = EdgeRig()

    @AfterEach
    fun close() = rig.close()

    @Test
    fun `a watcher that throws on every change leaves the status, the list and the collectors working`() {
        rig.onChange = { error("watcher failed") }
        rig.up()
        rig.exchange("one", "one")
        rig.link.status.value = LinkStatus(LinkState.NO_CONNECTION, started = true)
        rig.await("down seen") { !rig.store.value.link.connected }
        rig.link.status.value = LinkStatus(connected = true, started = true)
        rig.await("up seen") { rig.store.value.link.connected }
        rig.exchange("two", "two")
        assertEquals(listOf(true, false, true), rig.changes.map { it.up })
        assertEquals(4, rig.entries.size)
        assertEquals(emptyList<Throwable>(), rig.uncaught.toList(), "nothing escaped the status collector")
    }

    @Test
    fun `a watcher that throws a cancellation is swallowed like any other failure`() {
        rig.onChange = { throw CancellationException("watcher cancelled") }
        rig.up()
        rig.link.status.value = LinkStatus(LinkState.NO_CONNECTION, started = true)
        rig.await("down seen") { rig.store.value.link.started }
        rig.link.status.value = LinkStatus(connected = true, started = true)
        rig.await("up seen") { rig.store.value.link.connected }
        rig.exchange("still", "alive")
        assertEquals(emptyList<Throwable>(), rig.uncaught.toList())
    }

    @Test
    @Disabled("known gap: an owner that throws from answered() ends the messages collector")
    fun `an owner that throws when told of an answer does not stop the next answers`() {
        val calls = AtomicInteger()
        rig.onAnswer = { if (calls.incrementAndGet() == 1) error("owner failed") }
        rig.up()
        rig.link.answer("first")
        rig.await("first listed") { rig.entries.size == 1 }
        rig.link.answer("second")
        rig.await("second listed") { rig.entries.size == 2 }
    }

    @Test
    @Disabled("known gap: an owner that throws from revoked() ends the status collector, only linkChanged is guarded")
    fun `an owner that throws when told of Revoked still leaves the list wiped and the watcher told`() {
        rig.up()
        rig.exchange("question", "answer")
        rig.onRevoked = { error("owner failed") }
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.revoked }
        assertEquals(emptyList<ConversationEntry>(), rig.entries)
        rig.await("watcher told of the drop") { rig.changes.size == 2 }
        rig.link.status.value = LinkStatus(LinkState.REVOKED, started = true)
        rig.await("the status collector still runs") { rig.store.value.link.started }
    }

    @Test
    @Disabled("known gap: the flows of an earlier link object are never cancelled, so its answers are still listed")
    fun `an answer from the link of a revoked identity is not listed under the new one`() {
        val stale = rig.link
        rig.up()
        stale.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.revoked }
        val fresh = FakeConversationLink()
        rig.up(fresh)
        rig.await("not revoked") { !rig.controller.revoked }
        stale.answer("from the old identity")
        rig.settle()
        assertEquals(emptyList<ConversationEntry>(), rig.entries)
        assertEquals(emptyList<String>(), rig.answers.toList(), "the owner was not told either")
    }

    @Test
    @Disabled(
        "known gap: the flows of an earlier link object are never cancelled, " +
            "so its status still lands in the store",
    )
    fun `a status of the link of a revoked identity does not replace the status of the new one`() {
        val stale = rig.link
        rig.up()
        stale.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.revoked }
        val fresh = FakeConversationLink()
        rig.up(fresh)
        stale.status.value = LinkStatus(LinkState.NO_CONNECTION, started = true)
        rig.settle()
        assertTrue(rig.store.value.link.connected, "the new identity's link is connected")
    }

    @Test
    @Disabled("known gap: attach is for one caller (the link owner worker); two threads can both start the flows")
    fun `eight threads attaching the same link at once start one collector`() {
        repeat(ROUNDS) {
            val racing = EdgeRig()
            try {
                val barrier = CyclicBarrier(THREADS)
                val threads =
                    (1..THREADS).map {
                        thread {
                            barrier.await()
                            racing.controller.attach(racing.link)
                        }
                    }
                threads.forEach { it.join() }
                racing.settle()
                assertEquals(1, racing.link.messageCollectors.get(), "a second collector steals frames")
            } finally {
                racing.close()
            }
        }
    }

    private companion object {
        const val ROUNDS = 100
        const val THREADS = 8
    }
}
