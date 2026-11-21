// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

import app.hudcompanion.core.revoke.PersistedRevokedFlag
import app.hudcompanion.core.revoke.RevocationSequence
import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.core.revoke.RevokedFlagStorage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Listeners that change while a change is announced, writers on several threads, a failing disk, and revocation. */
class SettingObserverTest {
    private val rig = Rig()
    private val store = rig.store

    @Test
    fun `a listener added during an announcement hears the next change and not the current one`() {
        val late = mutableListOf<String>()
        var added: AutoCloseable? = null
        store.observe { _ -> if (added == null) added = store.observe { late += it.text } }
        store.set(SettingKeys.AUTO_OFF_S, 30)
        assertEquals(emptyList<String>(), late)
        store.set(SettingKeys.AUTO_OFF_S, 60)
        assertEquals(listOf("60"), late)
    }

    @Test
    fun `a listener that closes itself during an announcement hears that change once and no later one`() {
        val heard = mutableListOf<String>()
        var handle: AutoCloseable? = null
        handle =
            store.observe {
                heard += it.text
                handle?.close()
            }
        store.set(SettingKeys.AUTO_OFF_S, 30)
        store.set(SettingKeys.AUTO_OFF_S, 60)
        assertEquals(listOf("30"), heard)
    }

    @Test
    fun `a listener closed by another listener hears no later change`() {
        val heard = mutableListOf<String>()
        val victim = store.observe { heard += it.text }
        store.observe { victim.close() }
        store.set(SettingKeys.AUTO_OFF_S, 30)
        heard.clear()
        store.set(SettingKeys.AUTO_OFF_S, 60)
        assertEquals(emptyList<String>(), heard)
    }

    @Disabled(
        "known gap (IMPROVEMENT): a listener that writes inside its call makes later listeners hear the old value last",
    )
    @Test
    fun `the last value a listener hears is the stored one when another listener writes inside its call`() {
        val heard = mutableListOf<String>()
        store.observe { if (it.text == "30") store.set(SettingKeys.AUTO_OFF_S, 60) }
        store.observe { heard += it.text }
        store.set(SettingKeys.AUTO_OFF_S, 30)
        assertEquals("60", store.getText("display.auto_off_s"))
        assertEquals("60", heard.last())
    }

    @Disabled("known gap (IMPROVEMENT): closing one handle twice removes the registration of an equal listener")
    @Test
    fun `closing a handle twice leaves a second registration of an equal listener in place`() {
        val heard = AtomicInteger()
        val listener: (SettingChange) -> Unit = { heard.incrementAndGet() }
        val first = store.observe(listener)
        store.observe(listener)
        first.close()
        first.close()
        store.set(SettingKeys.AUTO_OFF_S, 30)
        assertEquals(1, heard.get())
    }

    @Test
    fun `a write the disk refuses throws, announces nothing and leaves the stored value and the next write intact`() {
        var failing = false
        val storage =
            object : SettingsStorage {
                val inner = MemStorage()

                override fun read(name: String): String? = inner.read(name)

                override fun write(
                    name: String,
                    text: String,
                ) {
                    check(!failing) { "disk full" }
                    inner.write(name, text)
                }
            }
        val flaky = SettingsStore(storage, rig.log)
        val heard = mutableListOf<String>()
        flaky.observe { heard += it.text }
        flaky.set(SettingKeys.AUTO_OFF_S, 30)
        failing = true
        assertThrows(IllegalStateException::class.java) { flaky.set(SettingKeys.AUTO_OFF_S, 60) }
        assertEquals(30, flaky.get(SettingKeys.AUTO_OFF_S))
        failing = false
        flaky.set(SettingKeys.AUTO_OFF_S, 60)
        assertEquals(listOf("30", "60"), heard)
        assertEquals(60, SettingsStore(storage, rig.log).get(SettingKeys.AUTO_OFF_S))
    }

    @Test
    fun `writers, readers and listeners on six threads end with a valid value, a quiet log and no exception`() {
        val pool = Executors.newFixedThreadPool(6)
        val start = CountDownLatch(1)
        val heard = AtomicInteger()
        val allowed = listOf(3, 5, 10, 15, 30, 60, 0)
        val jobs =
            List(6) { n ->
                pool.submit {
                    start.await()
                    repeat(400) { i ->
                        store.set(SettingKeys.AUTO_OFF_S, allowed[(i + n) % allowed.size])
                        store.setText("talk.follow_up_s", listOf("5", "8", "10", "15")[(i + n) % 4])
                        store.get(SettingKeys.AUTO_OFF_S)
                        store.getText("talk.follow_up_s")
                        store.observe { heard.incrementAndGet() }.close()
                    }
                }
            }
        val permanent = store.observe { heard.incrementAndGet() }
        start.countDown()
        jobs.forEach { it.get(60, TimeUnit.SECONDS) }
        pool.shutdown()
        permanent.close()
        assertTrue(store.get(SettingKeys.AUTO_OFF_S) in allowed)
        assertEquals(store.getText("display.auto_off_s"), rig.storage.values["display.auto_off_s"])
        assertEquals(emptyList<String>(), rig.log.lines)
        assertTrue(heard.get() > 0)
    }

    @Test
    fun `a revocation run leaves every v1 setting as it was`() {
        store.set(SettingKeys.AUTO_OFF_S, 60)
        store.set(SettingKeys.FACE_SIDE, FaceSide.RIGHT)
        store.setText("face.slots.dotmatrix", "w1=none")
        val before = rig.storage.values.toMap()
        val kept = mutableListOf<String>()
        val flag = PersistedRevokedFlag(HeldFlag())
        val sequence = RevocationSequence(flag) { kept += it }
        sequence.register(RevocationStep.PERSIST_FLAG) { flag.set("a".repeat(64)) }
        val result = sequence.run()
        assertEquals(emptyList<Any>(), result.failures)
        assertEquals(before, rig.storage.values)
        assertEquals(60, Rig(rig.storage).store.get(SettingKeys.AUTO_OFF_S))
        assertTrue(kept.none { it.contains("settings") })
    }

    private class HeldFlag : RevokedFlagStorage {
        private var held: String? = null

        override fun load(): String? = held

        override fun save(revokedIdentity: String?) {
            held = revokedIdentity
        }
    }
}
