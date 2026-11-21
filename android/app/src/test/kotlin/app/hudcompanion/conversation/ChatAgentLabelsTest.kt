// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkAgents
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The display name and description of each agent of the chat: the server's configured `name` and `about` of a lane
 * (`welcome.agents`), else the profile, else the lane; the chat's labels follow the same order.
 */
class ChatAgentLabelsTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { ChatRig(dir) }

    private val welcome =
        LinkAgents(
            lanes = listOf("assistant", "work", "beta"),
            names = mapOf("assistant" to "assistant", "work" to "work"),
            labels = mapOf("work" to "Work"),
            descriptions = mapOf("work" to "Builds and fixes the code"),
        )

    @Test
    fun `an agent with a name shows it, one without shows its profile, a lane with no item shows the lane`() {
        rig.log.welcomed(welcome)
        val shown = rig.view.agents.associate { it.lane to (it.displayName to it.about) }
        assertEquals("Work" to "Builds and fixes the code", shown["work"])
        assertEquals("assistant" to null, shown["assistant"])
        assertEquals("beta" to null, shown["beta"])
        val work = rig.view.agents.single { it.lane == "work" }
        assertEquals("work", work.name)
    }

    @Test
    fun `an answer on a named lane is labelled with the name, others with their own name`() {
        rig.log.welcomed(welcome)
        rig.log.replied(part("work", "built", agent = "work"))
        rig.log.replied(part("assistant", "hello", agent = "assistant"))
        rig.log.replied(part("beta", "numbers"))
        val (work, assistant, beta) = rig.messages
        assertEquals(ChatAuthor.Agent("Work"), rig.view.author(work))
        assertEquals(ChatAuthor.Agent("assistant"), rig.view.author(assistant))
        assertEquals(ChatAuthor.Agent("beta"), rig.view.author(beta))
    }

    @Test
    fun `a welcome without names leaves every agent as before`() {
        rig.log.welcomed(LinkAgents(listOf("assistant", "work"), mapOf("assistant" to "assistant", "work" to "work")))
        rig.log.replied(part("work", "built", agent = "work"))
        for (agent in rig.view.agents) {
            assertEquals(agent.name, agent.displayName)
            assertNull(agent.about)
        }
        assertEquals(ChatAuthor.Agent("work"), rig.view.author(rig.messages.single()))
    }

    @Test
    fun `the older positional constructor still builds an agent whose display name is its name`() {
        val agent = ChatAgent("work", "work", true, 0)
        assertEquals("work", agent.displayName)
        assertNull(agent.about)
    }
}
