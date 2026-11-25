// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.protocol.generated.WelcomeAgentsItem
import app.hudcompanion.protocol.generated.WelcomeBody
import app.hudcompanion.protocol.generated.WelcomeLimits
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

private const val ROBOT = "\uD83E\uDD16" // one code point outside the BMP, two UTF-16 units

private fun welcomeWith(vararg items: WelcomeAgentsItem): WelcomeBody =
    WelcomeBody(
        deviceId = "d1",
        serverTime = "2026-11-16T22:00:00Z",
        lanes = items.map { it.lane },
        limits = WelcomeLimits(65_536, 30),
        resumeFrom = 1,
        agents = items.toList(),
    )

/**
 * The display name and description of each `welcome.agents` item as the link hands them on: the server's `name` and
 * `about`, without control or bidi override characters and within 64 / 120 characters, else the profile, else the
 * lane; a welcome without them gives the agents as before.
 */
class LinkAgentsLabelsTest {
    @Test
    fun `an item with name and about shows them, one without shows its profile, a lane with no item the lane`() {
        val agents =
            agentsOf(
                welcomeWith(
                    WelcomeAgentsItem("alpha", "alpha", name = "Work", about = "Builds and fixes the code"),
                    WelcomeAgentsItem("assistant", "assistant"),
                ),
            )
        assertEquals("Work", agents.displayName("alpha"))
        assertEquals("Builds and fixes the code", agents.about("alpha"))
        assertEquals("assistant", agents.displayName("assistant"))
        assertNull(agents.about("assistant"))
        assertEquals("beta", agents.displayName("beta"))
        assertNull(agents.about("beta"))
    }

    @Test
    fun `a welcome without names gives the same agents as before`() {
        val agents = agentsOf(welcomeWith(WelcomeAgentsItem("alpha", "alpha"), WelcomeAgentsItem("work", "helper")))
        assertEquals(LinkAgents(listOf("alpha", "work"), mapOf("alpha" to "alpha", "work" to "helper")), agents)
    }

    @Test
    fun `control and bidi override characters are removed from name and about`() {
        val item = WelcomeAgentsItem("alpha", "alpha", name = "De\u0007v\u202e\n", about = "Bu\u2028ilds\u0085\u2066")
        val agents = agentsOf(welcomeWith(item))
        assertEquals("Dev", agents.displayName("alpha"))
        assertEquals("Builds", agents.about("alpha"))
    }

    @Test
    fun `a name of only removed characters falls back to the profile`() {
        val agents = agentsOf(welcomeWith(WelcomeAgentsItem("alpha", "alpha", name = "\u0000\u202e", about = "\n")))
        assertEquals("alpha", agents.displayName("alpha"))
        assertNull(agents.about("alpha"))
        assertEquals(emptyMap<String, String>(), agents.labels)
    }

    @Test
    fun `name and about are cut to 64 and 120 characters counted in code points`() {
        val item = WelcomeAgentsItem("alpha", "alpha", name = ROBOT.repeat(70), about = "a".repeat(130))
        val agents = agentsOf(welcomeWith(item))
        assertEquals(ROBOT.repeat(64), agents.displayName("alpha"))
        assertEquals("a".repeat(120), agents.about("alpha"))
        val exact = agentsOf(welcomeWith(WelcomeAgentsItem("alpha", "alpha", name = "n".repeat(64))))
        assertEquals("n".repeat(64), exact.displayName("alpha"))
    }

    @Test
    fun `the older positional constructor of LinkAgents still builds agents without labels`() {
        val agents = LinkAgents(listOf("alpha"), mapOf("alpha" to "alpha"))
        assertEquals("alpha", agents.displayName("alpha"))
        assertNull(agents.about("alpha"))
    }

    @Test
    fun `the welcome's upload cap is handed on as it came, and absent when the server takes no files`() {
        val item = WelcomeAgentsItem("alpha", "alpha")
        val capped = welcomeWith(item).copy(limits = WelcomeLimits(65_536, 30, maxUpload = 524_288_000))
        assertEquals(524_288_000L, agentsOf(capped).maxUpload)
        val open = welcomeWith(item).copy(limits = WelcomeLimits(65_536, 30, maxUpload = 0))
        assertEquals(0L, agentsOf(open).maxUpload)
        assertNull(agentsOf(welcomeWith(item)).maxUpload)
        assertNull(LinkAgents().maxUpload)
    }
}
