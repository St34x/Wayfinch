// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkAgents
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The agent picker as a pure model: rows, locks, the New mark, what a new list does to the switches. */
class AgentPickerModelTest {
    private val three =
        LinkAgents(
            lanes = listOf("assistant", "work", "alpha"),
            names = mapOf("assistant" to "assistant", "work" to "work", "alpha" to "alpha"),
            labels = mapOf("work" to "Work"),
            descriptions = mapOf("work" to "Builds code"),
        )

    private fun picker(
        picks: AgentPicks,
        home: String? = null,
    ) = AgentPicker(picks, home)

    @Test
    fun `a first list gives one row per entry, each with its name else its profile and its about`() {
        val rows = picker(AgentPicks().welcomed(three)).rows
        assertEquals(listOf("assistant", "work", "alpha"), rows.map { it.lane })
        assertEquals(listOf("assistant", "Work", "alpha"), rows.map { it.title })
        assertEquals(listOf(null, "Builds code", null), rows.map { it.about })
    }

    @Test
    fun `on a fresh install only the home agent is on, locked, and nothing is New`() {
        val picker = picker(AgentPicks().welcomed(three))
        assertEquals(setOf("assistant"), picker.on)
        assertEquals(listOf(PickerLock.HOME, PickerLock.NONE, PickerLock.NONE), picker.rows.map { it.lock })
        assertEquals(listOf(false, false, false), picker.rows.map { it.isNew })
        assertEquals(1 to 3, picker.count)
    }

    @Test
    fun `the home agent is first even when the server lists it later`() {
        val list = LinkAgents(listOf("work", "assistant"), mapOf("work" to "work", "assistant" to "assistant"))
        val picker = picker(AgentPicks().welcomed(list), home = "assistant")
        assertEquals(listOf("assistant", "work"), picker.rows.map { it.lane })
        assertEquals("assistant", picker.home)
    }

    @Test
    fun `the home switch cannot be turned off and the last on switch cannot either`() {
        val base = AgentPicks().welcomed(three)
        assertEquals(setOf("assistant"), picker(picker(base).switched("assistant", false)).on)
        val withDev = picker(base).switched("work", true)
        assertEquals(setOf("assistant", "work"), picker(withDev).on)
        val back = picker(withDev).switched("work", false)
        assertEquals(setOf("assistant"), picker(back).on)
    }

    @Test
    fun `with the home agent missing from the list the last agent on is locked and stays on`() {
        val list = LinkAgents(listOf("work", "alpha"), mapOf("work" to "work", "alpha" to "alpha"))
        val base = AgentPicks().welcomed(list)
        val picker = picker(base, home = "assistant")
        assertEquals(null, picker.home)
        assertEquals(setOf("work"), picker.on, "one agent is always on")
        assertEquals(PickerLock.LAST_ON, picker.rows.first { it.lane == "work" }.lock)
        assertEquals(setOf("work"), picker(picker.switched("work", false), "assistant").on)
        val both = picker.switched("alpha", true)
        assertEquals(listOf(PickerLock.NONE, PickerLock.NONE), picker(both, "assistant").rows.map { it.lock })
    }

    @Test
    fun `a new agent in a later list is off and New, and the old ones keep their switches`() {
        val first = AgentPicks().welcomed(LinkAgents(listOf("assistant", "work"), mapOf("assistant" to "assistant")))
        val set = picker(first).switched("work", true)
        val later = set.welcomed(three)
        val picker = picker(later)
        assertEquals(setOf("assistant", "work"), picker.on)
        val alpha = picker.rows.first { it.lane == "alpha" }
        assertFalse(alpha.on)
        assertTrue(alpha.isNew)
        assertFalse(picker.rows.first { it.lane == "work" }.isNew)
        assertEquals(2 to 3, picker.count)
    }

    @Test
    fun `New clears for every listed agent once the picker has been seen`() {
        val later = AgentPicks().welcomed(LinkAgents(listOf("assistant"))).welcomed(three)
        assertEquals(listOf(false, true, true), picker(later).rows.map { it.isNew })
        assertEquals(listOf(false, false, false), picker(later.seenAll()).rows.map { it.isNew })
    }

    @Test
    fun `an agent the server stops listing is forgotten, and when it returns it is off and New again`() {
        val on = picker(AgentPicks().welcomed(three)).let { it.switched("work", true) }
        val without = on.seenAll().welcomed(LinkAgents(listOf("assistant", "alpha")))
        assertEquals(setOf("assistant"), picker(without).on)
        assertEquals(listOf("assistant", "alpha"), without.listed.map { it.lane })
        val back = without.seenAll().welcomed(three)
        val work = picker(back).rows.first { it.lane == "work" }
        assertFalse(work.on)
        assertTrue(work.isNew)
    }

    @Test
    fun `a welcome with no agents keeps the last known list`() {
        val known = AgentPicks().welcomed(three)
        assertEquals(known, known.welcomed(LinkAgents()))
    }

    @Test
    fun `a lane that is not in the list is no business of the picker`() {
        val base = AgentPicks().welcomed(three)
        val picker = picker(base)
        assertTrue(picker.shows("gone"))
        assertTrue(picker.shows(null))
        assertFalse(picker.shows("work"))
        assertEquals(picker.on, picker(picker.switched("gone", true)).on)
    }
}
