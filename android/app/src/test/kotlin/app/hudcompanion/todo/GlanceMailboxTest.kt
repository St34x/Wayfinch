// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import app.hudcompanion.moduleapi.glance.GlancePort
import app.hudcompanion.moduleapi.glance.GlanceRefusedException
import app.hudcompanion.moduleapi.glance.GlanceValue
import app.hudcompanion.moduleapi.glance.GlyphId
import app.hudcompanion.modules.todo.KIND_OPEN
import app.hudcompanion.modules.todo.TODO_MANIFEST
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.assertTimeoutPreemptively
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * SEC S5/S6: the glance port of the app returns at once. The revocation's step 5 publishes from inside the sequence's
 * lock, so a hub thread stuck in its own hand-on must not stall the wipe.
 */
class GlanceMailboxTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `the revocation finishes while the hub thread is stuck inside a hand-on of the same port`() {
        val rig = EntryRig(dir)
        rig.entry.module.start(contextWith(rig.entry.glances))
        rig.entry.book.seed()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stuck =
            object : GlancePort {
                override fun publish(
                    kind: String,
                    value: GlanceValue?,
                ) {
                    inside.countDown()
                    release.await(30, TimeUnit.SECONDS)
                }
            }
        val hub = Thread { rig.entry.glances.drainTo(stuck) }.apply { start() }
        try {
            assertTrue(inside.await(5, TimeUnit.SECONDS), "the hub never reached the hand-on")
            val result = assertTimeoutPreemptively(Duration.ofSeconds(3)) { rig.seq.sequence.run() }
            assertEquals(emptyList<Any>(), result.failures)
        } finally {
            release.countDown()
            hub.join(5_000)
        }
        val after = RecordingPort().also { rig.entry.glances.drainTo(it) }
        assertEquals(GlanceValue(GlyphId.LIST, "0"), after.seen.last { it.first == KIND_OPEN }.second)
    }

    @Test
    fun `an undeclared kind is refused at once and the newest value per kind wins`() {
        val mailbox = GlanceMailbox(TODO_MANIFEST)
        assertThrows<GlanceRefusedException> { mailbox.publish("todo.title", GlanceValue(GlyphId.LIST, "1")) }
        mailbox.publish(KIND_OPEN, GlanceValue(GlyphId.LIST, "1"))
        mailbox.publish(KIND_OPEN, GlanceValue(GlyphId.LIST, "2"))
        val port = RecordingPort().also { mailbox.drainTo(it) }
        assertEquals(listOf(KIND_OPEN to GlanceValue(GlyphId.LIST, "2")), port.seen)
        assertEquals(emptyList<Any>(), RecordingPort().also { mailbox.drainTo(it) }.seen)
    }
}
