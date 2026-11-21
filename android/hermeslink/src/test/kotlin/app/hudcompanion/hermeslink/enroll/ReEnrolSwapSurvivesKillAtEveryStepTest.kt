// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.enroll.SwapWorld.Companion.NEW_ALIAS
import app.hudcompanion.hermeslink.enroll.SwapWorld.Companion.STEPS
import app.hudcompanion.hermeslink.identity.Token
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * T1.376a R3-2, ARC-3 (`ReEnrolSwapSurvivesKillAtEveryStepTest`): a process killed before or after every write of a
 * swap, then started again ([IdentitySwap.resume]), leaves exactly one complete identity: the OLD one when the kill
 * came before the commit record was on disk, the NEW one from then on. Planted negatives: four broken orders go red.
 */
class ReEnrolSwapSurvivesKillAtEveryStepTest {
    /** Every kill point and the identity a restart must leave. */
    private val points: List<Pair<String, String>> =
        STEPS.flatMap { step -> listOf("before:$step", "after:$step") }.map { point ->
            point to if (point == "before:stage" || point == "after:stage" || point == "before:commit") "OLD" else "NEW"
        }

    /** The kill points at which [run] (one commit with the kill planted) and a restart do NOT leave the right one. */
    private fun broken(run: (SwapWorld) -> Unit): List<String> =
        points.mapNotNull { (point, expected) ->
            val world = SwapWorld().apply { faults += point }
            val killed = runCatching { run(world) }.exceptionOrNull() is Kill
            world.faults.clear()
            world.swap().resume()
            val clean = world.record == null && world.stagedToken == null && world.stagedOrigin == null
            point.takeUnless { killed && clean && world.complete() == expected }
        }

    @Test
    fun `a kill at every step then a restart leaves exactly one complete identity, old before the commit, new after`() {
        assertEquals(20, points.size) // 10 steps incl. stop_old (SEC-SPEC-02) and the two staged deletes (REV R-1)
        assertEquals(emptyList<String>(), broken { it.swap().commit(SwapWorld.newIdentity()) })
    }

    /**
     * REV R-1: a kill between the two deletes of the staged files (token file gone, trust file still there) must not
     * leave a swap record behind: the link would be refused (`swapping`) for good while the phone shows enrolled. The
     * restart drops the half-wiped files and keeps the installed new identity.
     */
    @Test
    fun `a kill between the two staged deletes leaves no record and the restart keeps the new identity`() {
        val world = SwapWorld().apply { faults += "after:unstage_token" }
        assertThrows<Kill> { world.swap().commit(SwapWorld.newIdentity()) }
        assertNull(world.record, "the record outlived the commit: the owner would refuse every link")
        assertEquals(Staged.Damaged, world.staged.load())
        world.faults.clear()
        assertNull(world.swap().resume())
        assertEquals("NEW", world.complete())
        assertEquals(Staged.Absent, world.staged.load())
    }

    /** REV R-1 planted negative: the old order (the staged files wiped before the record is cleared) goes red. */
    @Test
    fun `planted negative - the staged files wiped before the record is cleared goes red between the deletes`() {
        val red =
            broken { world ->
                val wipeFirst =
                    object : SwapRecord by world.swapRecord {
                        override fun clear(): Boolean = world.staged.wipe() && world.swapRecord.clear()
                    }
                IdentitySwap(world.staged, wipeFirst, world.current) {}.commit(SwapWorld.newIdentity())
            }
        assertTrue("after:unstage_token" in red, "$red")
    }

    @Test
    fun `without a kill the swap ends with the new identity only and a second resume does nothing`() {
        val world = SwapWorld()
        assertEquals(IdentitySwap.Outcome.SWAPPED, world.swap().commit(SwapWorld.newIdentity()))
        assertEquals("NEW", world.complete())
        assertNull(world.swap().resume())
        assertEquals("NEW", world.complete())
    }

    @Test
    fun `planted negative - the old token overwritten before the commit goes red`() {
        val red =
            broken { world ->
                world.current.saveToken(Token(SwapWorld.NEW_TOKEN))
                world.swap().commit(SwapWorld.newIdentity())
            }
        assertTrue("before:stage" in red, "$red")
    }

    @Test
    fun `planted negative - the old key retired (new key installed) before the commit goes red`() {
        val red =
            broken { world ->
                world.current.install(NEW_ALIAS, byteArrayOf(1))
                world.swap().commit(SwapWorld.newIdentity())
            }
        assertTrue("before:stage" in red, "$red")
    }

    @Test
    fun `planted negative - a restart that does not see the commit record goes red`() {
        val red =
            points.mapNotNull { (point, expected) ->
                val world = SwapWorld().apply { faults += point }
                runCatching { world.swap().commit(SwapWorld.newIdentity()) }
                world.faults.clear()
                val blind =
                    object : SwapRecord by world.swapRecord {
                        override fun read(): SwapCommit? = null
                    }
                IdentitySwap(world.staged, blind, world.current) {}.resume()
                point.takeUnless { world.complete() == expected }
            }
        assertTrue("after:token" in red, "$red")
    }

    @Test
    fun `a kill and a second kill during the resume still end with the new identity`() {
        val world = SwapWorld().apply { faults += "after:flags" }
        assertThrows<Kill> { world.swap().commit(SwapWorld.newIdentity()) }
        world.faults.clear()
        world.faults += "after:install"
        assertThrows<Kill> { world.swap().resume() }
        world.faults.clear()
        assertEquals(IdentitySwap.Outcome.SWAPPED, world.swap().resume())
        assertEquals("NEW", world.complete())
    }
}
