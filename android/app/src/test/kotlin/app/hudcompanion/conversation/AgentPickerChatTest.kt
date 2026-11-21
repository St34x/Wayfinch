// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkAgents
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File

/**
 * The agent picker through [ChatLog] and its sealed store: what a switch does to the chat, what survives a restart,
 * what a new `welcome` does, and that an old store (version 1, no picks) still opens with every message.
 */
class AgentPickerChatTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { ChatRig(dir) }
    private val three =
        LinkAgents(listOf("assistant", "work", "alpha"), mapOf("assistant" to "assistant", "work" to "work"))

    private fun answered(lane: String): String {
        val text = "from $lane"
        rig.log.replied(part(lane, text, agent = lane))
        return text
    }

    private fun shownTexts(filter: ChatFilter = ChatFilter.All): List<String> = rig.view.shown(filter).map { it.text }

    private fun ChatRig.picker(): AgentPicker = checkNotNull(view.picker) { "the phone has no list yet" }

    private fun ChatRig.listedLanes(): List<String> = view.picks.listed.map { it.lane }

    @Test
    fun `a switch-off hides the agent in the drum and its messages, the store keeps them, on brings them back`() {
        rig.log.welcomed(three)
        rig.log.switched("work", true)
        val first = answered("work")
        val front = answered("assistant")
        val second = answered("work")
        assertEquals(listOf(first, front, second), shownTexts())
        rig.log.switched("work", false)
        assertEquals(listOf(front), shownTexts())
        assertEquals(emptyList<String>(), shownTexts(ChatFilter.Agent("work")))
        assertEquals(listOf("assistant"), rig.view.drum.map { it.lane })
        assertEquals(3, rig.messages.size, "nothing is removed from the store")
        rig.log.switched("work", true)
        assertEquals(listOf(first, front, second), shownTexts())
        assertEquals(listOf("assistant", "work"), rig.view.drum.map { it.lane })
    }

    @Test
    fun `an answer for an off agent is stored, shown and counted unread for no one until it is switched on`() {
        rig.log.welcomed(three)
        val text = answered("alpha")
        assertEquals(1, rig.messages.size)
        assertEquals(emptyList<String>(), shownTexts())
        assertEquals(0, rig.view.unreadAll)
        assertEquals(0, rig.agents.first { it.lane == "alpha" }.unread)
        rig.log.switched("alpha", true)
        assertEquals(listOf(text), shownTexts())
    }

    @Test
    fun `the switches, the list and the seen set survive a restart`() {
        rig.log.welcomed(three)
        rig.log.switched("work", true)
        rig.log.pickerClosed()
        val again = rig.restarted()
        assertEquals(setOf("assistant", "work"), again.view.picker?.on)
        assertEquals(listOf("assistant", "work", "alpha"), again.listedLanes())
        assertEquals(listOf(false, false, false), again.picker().rows.map { it.isNew })
    }

    @Test
    fun `offline after a restart the picker still opens the last known list`() {
        rig.log.welcomed(three)
        val again = rig.restarted()
        assertEquals(listOf("assistant", "work", "alpha"), again.picker().rows.map { it.lane })
        assertEquals(listOf("assistant", "work", "alpha"), again.agents.map { it.lane })
    }

    @Test
    fun `a new agent at a reconnect is a new off row and the drum does not change`() {
        rig.log.welcomed(LinkAgents(listOf("assistant", "work")))
        rig.log.switched("work", true)
        rig.log.pickerClosed()
        val drumBefore = rig.view.drum.map { it.lane }
        rig.log.welcomed(three)
        val alpha = rig.picker().rows.first { it.lane == "alpha" }
        assertFalse(alpha.on)
        assertTrue(alpha.isNew)
        assertEquals(drumBefore, rig.view.drum.map { it.lane })
    }

    @Test
    fun `an agent removed from the list leaves the picker and the drum, its messages stay, it returns off`() {
        rig.log.welcomed(three)
        rig.log.switched("work", true)
        val text = answered("work")
        rig.log.welcomed(LinkAgents(listOf("assistant", "alpha")))
        assertEquals(listOf("assistant", "alpha"), rig.picker().rows.map { it.lane })
        assertEquals(listOf("assistant"), rig.view.drum.map { it.lane })
        assertEquals(listOf(text), shownTexts(), "an unlisted agent's messages stay readable")
        rig.log.welcomed(three)
        assertFalse("work" in rig.picker().on)
        assertEquals(emptyList<String>(), shownTexts(), "back in the list, off: hidden again")
    }

    @Test
    fun `a locked or unlisted switch changes nothing in the store`() {
        rig.log.welcomed(three)
        rig.log.switched("assistant", false)
        rig.log.switched("nobody", true)
        assertEquals(setOf("assistant"), rig.view.picker?.on)
    }

    @Test
    fun `a spoken question or an All message does not go to an agent that is switched off`() {
        rig.log.welcomed(three)
        rig.log.switched("work", true)
        rig.log.update(ChatSettings(allWritesTo = Addressee.LAST_PICKED, voiceTo = Addressee.LAST_PICKED))
        rig.log.showing(ChatFilter.Agent("work"))
        assertEquals("work", rig.log.voiceAddressee())
        assertEquals("work", rig.log.addressee(ChatFilter.All))
        rig.log.switched("work", false)
        assertNull(rig.log.voiceAddressee())
        assertNull(rig.log.addressee(ChatFilter.All))
    }

    @Test
    fun `a revocation destroys the picks with the store`() {
        rig.log.welcomed(three)
        rig.log.switched("work", true)
        assertTrue(rig.log.wipe())
        assertEquals(AgentPicks(), rig.view.picks)
        assertEquals(AgentPicks(), rig.restarted().view.picks)
    }

    @Test
    fun `a store written before the picker existed opens with all its messages and no picks`() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(1) // the first version of the file
            repeat(4) { out.writeInt(0) } // history keep-all, then the two addressees
            out.writeInt(-1) // no home lane
            repeat(3) { out.writeInt(0) } // no names, no unread counts, no messages
        }
        File(dir, "files/chat").mkdirs()
        File(dir, "files/chat/log.bin").writeBytes(rig.sealer.seal(bytes.toByteArray()))
        val old = rig.restarted()
        assertFalse(old.view.earlierUnreadable)
        assertEquals(AgentPicks(), old.view.picks)
        assertNull(old.view.picker)
        old.log.welcomed(three)
        assertEquals(3, old.picker().rows.size)
    }
}
