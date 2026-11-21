// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import app.hudcompanion.core.revoke.PersistedRevokedFlag
import app.hudcompanion.core.revoke.RevocationSequence
import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.core.revoke.RevokedFlagStorage
import app.hudcompanion.todo.registerTodoWipe
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** SAT-DT-264-03 with the real `RevocationSequence`: the step-5 entry, flag first, re-run after a crash. */
class TodoRevocationTest {
    @TempDir
    lateinit var dir: File

    private val stored = arrayOfNulls<String>(1)
    private val flag =
        PersistedRevokedFlag(
            object : RevokedFlagStorage {
                override fun load(): String? = stored[0]

                override fun save(revokedIdentity: String?) {
                    stored[0] = revokedIdentity
                }
            },
        )
    private val logged = mutableListOf<String>()
    private val sequence =
        RevocationSequence(flag) { logged += it }.apply {
            register(RevocationStep.PERSIST_FLAG) { flag.set("a".repeat(64)) }
        }

    @Test
    fun `revocation leaves no item, on disk or in memory, and the flag was stored before the wipe`() {
        val rig = StoreRig(dir)
        val book = rig.book()
        book.add("Buy milk")
        book.add("Call the bank")
        var flagAtWipe: Boolean? = null
        rig.sealer.onDestroy = { flagAtWipe = flag.isSet() }
        registerTodoWipe(sequence, book)
        val result = sequence.run()
        assertEquals(emptyList<Any>(), result.failures)
        assertEquals(true, flagAtWipe, "the wipe ran before the revoked flag was stored")
        assertEquals(TodoList.EMPTY, book.list)
        assertEquals(TodoList.EMPTY, rig.book().list)
        assertTrue(rig.files().isEmpty(), rig.files().keys.toString())
        assertTrue(rig.sealer.destroyed)
    }

    @Test
    fun `a wipe cut mid-way is reported, reads as empty and is finished by the re-run at start`() {
        val rig = StoreRig(dir)
        val book = rig.book()
        book.add("Renew passport")
        rig.sealer.failDestroy = 1
        registerTodoWipe(sequence, book)
        val first = sequence.run()
        assertEquals(listOf(RevocationStep.WIPE_CONTENT), first.failures.map { it.step })
        assertEquals(TodoList.EMPTY, rig.book().list)
        logged.forEach { assertFalse(it.contains("Renew"), it) }
        val again = sequence.resumeAtStart()
        assertEquals(emptyList<Any>(), again?.failures)
        assertTrue(rig.files().isEmpty())
        assertTrue(rig.sealer.destroyed)
    }

    @Test
    fun `the entry is exactly one step-5 hook`() {
        val rig = StoreRig(dir)
        val seen = mutableListOf<RevocationStep>()
        val probe = RevocationSequence(flag) {}
        RevocationStep.entries.forEach { step -> probe.register(step) { seen += step } }
        registerTodoWipe(probe, rig.book())
        rig.sealer.onDestroy = { seen += RevocationStep.WIPE_CONTENT }
        probe.run()
        val step5 = RevocationStep.WIPE_CONTENT
        val expected = RevocationStep.entries.flatMap { if (it == step5) listOf(it, it) else listOf(it) }
        assertEquals(expected, seen)
    }
}
