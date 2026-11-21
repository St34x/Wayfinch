// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import app.hudcompanion.core.revoke.PersistedRevokedFlag
import app.hudcompanion.core.revoke.RevocationSequence
import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.core.revoke.RevokedFlagStorage
import app.hudcompanion.todo.registerTodoWipe
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The acceptance "revocation leaves no item", driven through the real `RevocationSequence` with crash images. */
class RevocationWipeSequenceTest {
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
    private val events = mutableListOf<String>()

    private fun sequence(): RevocationSequence =
        RevocationSequence(flag) { events += "log:$it" }.apply {
            register(RevocationStep.PERSIST_FLAG) { flag.set("b".repeat(64)) }
        }

    @Test
    fun `an access-denied style signal wipes nothing and a revocation signal wipes everything`() {
        val rig = SpyRig(dir)
        val book = rig.book().also { it.add("Pay rent") }
        val sequence = sequence().also { registerTodoWipe(it, book) }
        assertNull(sequence.onSignal(false))
        assertEquals(listOf("Pay rent"), rig.book().titles)
        assertTrue(sequence.onSignal(true)?.failures?.isEmpty() == true)
        assertEquals(TodoList.EMPTY, rig.book().list)
        assertEquals(emptySet<String>(), rig.paths())
    }

    @Test
    fun `the wipe runs in step 5 after the flag, before the audit, and a failed wipe stops no later step`() {
        val rig = SpyRig(dir)
        val book = rig.book().also { it.add("Pay rent") }
        val sequence = sequence()
        RevocationStep.entries.forEach { step -> sequence.register(step) { events += "step:${step.ordinal}" } }
        registerTodoWipe(sequence, book)
        rig.sealer.atDestroy = { events += "todo-destroy flagSet=${flag.isSet()}" }
        rig.sealer.inner.failDestroy = 1
        val result = sequence.run()
        assertEquals(listOf(RevocationStep.WIPE_CONTENT), result.failures.map { it.step })
        val order = events.filter { it.startsWith("step:") || it.startsWith("todo-destroy") }
        val destroyAt = order.indexOf("todo-destroy flagSet=true")
        assertTrue(destroyAt > order.indexOf("step:3"), order.toString())
        assertTrue(destroyAt < order.indexOf("step:6"), order.toString())
        assertTrue(order.contains("step:6"), "the audit step did not run after the failed wipe")
        events.forEach { assertTrue(!it.contains("Pay rent"), it) }
    }

    @Test
    fun `a process death right after the flag is finished by the resume at the next start with the key intact`() {
        val rig = SpyRig(dir)
        rig.book().add("Book flights")
        flag.set("c".repeat(64))
        pendingFlag(dir).createNewFile()
        val again = SpyRig(dir, rig.sealer)
        val book = again.book()
        assertEquals(TodoList.EMPTY, book.list)
        val sequence = sequence().also { registerTodoWipe(it, book) }
        val result = sequence.resumeAtStart()
        assertEquals(emptyList<Any>(), result?.failures)
        assertEquals(emptySet<String>(), again.paths())
        assertTrue(rig.sealer.inner.destroyed)
    }

    @Test
    fun `running the sequence twice is harmless and a later start with no flag set resumes nothing`() {
        val rig = SpyRig(dir)
        val book = rig.book().also { it.add("Call mum") }
        val sequence = sequence().also { registerTodoWipe(it, book) }
        assertTrue(sequence.run().failures.isEmpty())
        assertTrue(sequence.run().failures.isEmpty())
        assertEquals(emptySet<String>(), rig.paths())
        val fresh = RevocationSequence(PersistedRevokedFlag(NoFlagStorage)) {}
        assertNull(fresh.resumeAtStart())
    }

    private object NoFlagStorage : RevokedFlagStorage {
        override fun load(): String? = null

        override fun save(revokedIdentity: String?) = Unit
    }
}
