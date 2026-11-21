// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.conversation.ChatFilter
import app.hudcompanion.conversation.ChatRig
import app.hudcompanion.conversation.part
import app.hudcompanion.hermeslink.link.LinkAgents
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The Assistant tab model over the agent picker: the drum, the fall back to the home agent, the button's counts. */
class AssistantPickerUiTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { ChatRig(dir) }
    private val three = LinkAgents(listOf("assistant", "work", "alpha"))

    private fun ui(wanted: String?) = assistantChatUi(AssistantFacts(rig.view), wanted)

    @Test
    fun `the drum lists the switched-on agents only and a fresh install has no drum`() {
        rig.log.welcomed(three)
        assertEquals(listOf("assistant"), ui(null).agents.map { it.lane })
        assertEquals(false, ui(null).chip)
        rig.log.switched("alpha", true)
        assertEquals(listOf("assistant", "alpha"), ui(null).agents.map { it.lane })
        assertEquals(true, ui(null).chip)
    }

    @Test
    fun `when the picked agent is switched off the pick falls to the home agent and its chat shows`() {
        rig.log.welcomed(three)
        rig.log.switched("work", true)
        rig.log.replied(part("work", "from work"))
        rig.log.replied(part("assistant", "from home"))
        assertEquals("work", ui("work").agent?.lane)
        assertEquals(listOf("from work"), ui("work").items.map { (it as AssistantItem.Answer).text })
        rig.log.switched("work", false)
        val after = ui("work")
        assertEquals("assistant", after.agent?.lane)
        assertEquals(ChatFilter.All, after.filter, "one agent on: no chip, everything shown")
        assertEquals(listOf("from home"), after.items.map { (it as AssistantItem.Answer).text })
    }

    @Test
    fun `the button counts the agents on and the agents listed, and has no count before a list`() {
        assertNull(ui(null).switchedOn)
        rig.log.welcomed(three)
        rig.log.switched("work", true)
        assertEquals(2, ui(null).switchedOn)
        assertEquals(3, ui(null).listed)
    }

    @Test
    fun `an agent that is on again is picked again from the same wish`() {
        rig.log.welcomed(three)
        rig.log.switched("work", true)
        rig.log.switched("work", false)
        assertEquals("assistant", ui("work").agent?.lane)
        rig.log.switched("work", true)
        assertEquals("work", ui("work").agent?.lane)
    }

    @Test
    fun `before any list the tab shows every agent the store knows, as it always did`() {
        rig.log.replied(part("work", "old answer"))
        assertEquals(listOf("work"), ui(null).agents.map { it.lane })
        assertEquals(null, ui(null).listed)
    }
}
