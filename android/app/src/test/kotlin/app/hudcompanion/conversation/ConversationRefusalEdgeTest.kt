// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Lane refusals that name nothing sent, something old, something already gone, or the same id again. */
class ConversationRefusalEdgeTest {
    private val rig = EdgeRig()

    @AfterEach
    fun close() = rig.close()

    private fun refuse(
        id: String,
        code: String = "lane_unrouted",
    ) = rig.link.lanes.trySend(LaneRefusal(id, code))

    @Test
    fun `a refusal before anything was sent changes nothing, not even for an empty id`() {
        rig.up()
        val before = rig.store.value
        refuse("ghost")
        refuse("")
        rig.settle()
        assertEquals(before, rig.store.value)
    }

    @Test
    fun `ids that differ by case or a space from the sent id are other ids`() {
        rig.up()
        assertTrue(rig.controller.send("question", available = true, via = rig.link))
        listOf("ID1", "id1 ", " id1", "id", "id10", "id1\u0000").forEach { refuse(it) }
        rig.settle()
        assertNull(rig.store.value.refusal)
        refuse("id1", "lane_forbidden")
        rig.await("the exact id shows") { rig.store.value.refusal == "lane_forbidden" }
    }

    @Test
    fun `the same refusal many times is one refusal and leaves the list and the field alone`() {
        rig.up()
        rig.controller.send("question", available = true, via = rig.link)
        repeat(REPEATS) { refuse("id1") }
        rig.await("shown") { rig.store.value.refusal == "lane_unrouted" }
        rig.settle()
        assertEquals(listOf(ConversationEntry("question", true)), rig.entries)
        assertEquals("question", rig.store.value.held)
        assertEquals("id1", rig.store.value.sentId)
    }

    @Test
    fun `a refusal of the first of two sends is dropped and one of the second shows`() {
        rig.up()
        rig.controller.send("first", available = true, via = rig.link)
        rig.controller.send("second", available = true, via = rig.link)
        refuse("id1", "lane_forbidden")
        rig.settle()
        assertNull(rig.store.value.refusal, "id1 is not the last sent id")
        refuse("id2", "lane_unrouted")
        rig.await("the second shows") { rig.store.value.refusal == "lane_unrouted" }
        assertEquals("second", rig.store.value.held)
    }

    @Test
    fun `a new send clears the refusal of the one before and the old id no longer applies`() {
        rig.up()
        rig.controller.send("first", available = true, via = rig.link)
        refuse("id1")
        rig.await("shown") { rig.store.value.refusal != null }
        rig.controller.send("first", available = true, via = rig.link)
        assertNull(rig.store.value.refusal, "the resend starts clean")
        refuse("id1")
        rig.settle()
        assertNull(rig.store.value.refusal, "the first id is not the last one any more")
    }

    @Test
    fun `a refusal that arrives after Revoked has nothing to name and is dropped`() {
        rig.up()
        rig.controller.send("question", available = true, via = rig.link)
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.revoked }
        refuse("id1")
        rig.settle()
        assertNull(rig.store.value.refusal)
        assertNull(rig.store.value.sentId)
        assertEquals(emptyList<ConversationEntry>(), rig.entries)
    }

    private companion object {
        const val REPEATS = 200
    }
}
