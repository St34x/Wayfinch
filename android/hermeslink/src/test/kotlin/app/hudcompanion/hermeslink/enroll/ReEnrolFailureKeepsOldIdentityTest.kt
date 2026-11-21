// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.enroll.IdentitySwap.Outcome
import app.hudcompanion.hermeslink.enroll.SwapWorld.Companion.NEW_ALIAS
import app.hudcompanion.hermeslink.enroll.SwapWorld.Companion.NEW_TOKEN
import app.hudcompanion.hermeslink.enroll.SwapWorld.Companion.OLD_TOKEN
import app.hudcompanion.hermeslink.enroll.SwapWorld.Companion.STEPS
import app.hudcompanion.hermeslink.enroll.SwapWorld.Companion.UNSTAGE
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * T1.376a R3-1 / R3-2 (E103, E95, INV-4) on the swap alone: a step that fails or throws before the commit leaves the
 * old identity whole and usable; after the commit the record stays and the next start finishes the NEW identity; a
 * revocation of the old identity during the wait (E95) does not stop the attempt; unreadable state touches nothing.
 */
class ReEnrolFailureKeepsOldIdentityTest {
    private val beforeCommit = listOf("stage", "commit")

    @Test
    fun `a step that fails or throws before the commit leaves the old identity untouched and nothing staged`() {
        for (kind in listOf("fail", "throw")) {
            for (step in beforeCommit) {
                val world = SwapWorld().apply { faults += "$kind:$step" }
                assertEquals(Outcome.NOT_COMMITTED, world.swap().commit(SwapWorld.newIdentity()), "$kind:$step")
                assertEquals("OLD", world.complete(), "$kind:$step")
                assertTrue(SwapWorld.OLD_ALIAS in world.aliases, "$kind:$step")
                assertNull(world.stagedToken, "$kind:$step")
                assertNull(world.record, "$kind:$step")
            }
        }
    }

    @Test
    fun `a step that fails or throws after the commit keeps the record and the next start finishes the new identity`() {
        for (kind in listOf("fail", "throw")) {
            for (step in STEPS - beforeCommit - UNSTAGE) {
                val world = SwapWorld().apply { faults += "$kind:$step" }
                assertEquals(Outcome.UNFINISHED, world.swap().commit(SwapWorld.newIdentity()), "$kind:$step")
                assertNotNull(world.record, "$kind:$step")
                world.faults.clear()
                assertEquals(Outcome.SWAPPED, world.swap().resume(), "$kind:$step")
                assertEquals("NEW", world.complete(), "$kind:$step")
                assertNull(world.record, "$kind:$step")
            }
        }
    }

    /** REV R-1: the staged deletes come after the record is cleared; a failed one leaves what the next start drops. */
    @Test
    fun `a staged delete that fails or throws after the record is cleared still swaps, the restart drops the rest`() {
        for (kind in listOf("fail", "throw")) {
            for (step in UNSTAGE) {
                val world = SwapWorld().apply { faults += "$kind:$step" }
                assertEquals(Outcome.SWAPPED, world.swap().commit(SwapWorld.newIdentity()), "$kind:$step")
                assertNull(world.record, "$kind:$step")
                world.faults.clear()
                assertNull(world.swap().resume(), "$kind:$step")
                assertEquals("NEW", world.complete(), "$kind:$step")
                assertNull(world.stagedToken ?: world.stagedOrigin, "$kind:$step")
            }
        }
    }

    @Test
    fun `E95 - the old identity revoked during the wait, the pending key kept, success commits the new one`() {
        val world = SwapWorld()
        world.revokeCurrent()
        assertEquals(setOf(NEW_ALIAS), world.aliases)
        assertEquals(Outcome.SWAPPED, world.swap().commit(SwapWorld.newIdentity()))
        assertEquals("NEW", world.complete())
        assertFalse(world.revoked)
    }

    @Test
    fun `E95 at the next start - a kill after the commit, the revocation re-run first, the resume still ends new`() {
        val world = SwapWorld().apply { faults += "after:token" }
        assertThrows<Kill> { world.swap().commit(SwapWorld.newIdentity()) }
        world.faults.clear()
        world.revokeCurrent() // the revocation's start re-run wipes the current token, trust and old key
        assertEquals(Outcome.SWAPPED, world.swap().resume())
        assertEquals("NEW", world.complete())
    }

    @Test
    fun `an unreadable record touches nothing - neither identity is written or wiped`() {
        val world = SwapWorld().apply { faults += "after:commit" }
        assertThrows<Kill> { world.swap().commit(SwapWorld.newIdentity()) }
        world.faults.clear()
        world.recordUnreadable = true
        assertEquals(Outcome.UNFINISHED, world.swap().resume())
        assertEquals("OLD", world.complete())
        assertEquals(NEW_TOKEN, world.stagedToken)
    }

    @Test
    fun `damaged staged records under a commit touch nothing and keep the record`() {
        val world = SwapWorld().apply { faults += "after:commit" }
        assertThrows<Kill> { world.swap().commit(SwapWorld.newIdentity()) }
        world.faults.clear()
        world.stagedDamaged = true
        assertEquals(Outcome.UNFINISHED, world.swap().resume())
        assertEquals("OLD", world.complete())
        assertNotNull(world.record)
    }

    @Test
    fun `no swap - the resume does nothing and the log never carries a token`() {
        val world = SwapWorld()
        assertNull(world.swap().resume())
        assertEquals("OLD", world.complete())
        world.faults += "fail:install"
        world.swap().commit(SwapWorld.newIdentity())
        world.faults.clear()
        world.swap().resume()
        assertTrue(world.lines.isNotEmpty())
        assertTrue(world.lines.none { OLD_TOKEN in it || NEW_TOKEN in it || "example" in it }, "${world.lines}")
    }
}
