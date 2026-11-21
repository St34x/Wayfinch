// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private class SharedStorage : SettingsStorage {
    val values = ConcurrentHashMap<String, String>()

    override fun read(name: String): String? = values[name]

    override fun write(
        name: String,
        text: String,
    ) {
        values[name] = text
    }
}

/**
 * A gate table that parks the thread named [parked] inside `GlassesSettingsGate.open`, which `QuickRowInputs` calls
 * after its three store reads and outside the store lock: the one place where a test can hold a reader between its
 * reads and its publish without the store lock blocking the other thread.
 */
private class ParkingTable(
    private val parked: String,
) : Map<Int, Set<Int>> by emptyMap() {
    val arrived = CountDownLatch(1)
    val release = CountDownLatch(1)

    override fun get(key: Int): Set<Int>? {
        if (Thread.currentThread().name == parked) {
            arrived.countDown()
            release.await(WAIT_S, TimeUnit.SECONDS)
        }
        return null
    }

    companion object {
        const val WAIT_S = 10L
    }
}

/**
 * The two ways the published state can end up different from the store while nothing changes any more (the review's
 * I-1 and a lost update between two writers). Both are deterministic: a thread is parked between its reads and its
 * publish. Kept disabled because they fail on the T1.419 head; enable them with the fix.
 */
class QuickRowInputsStaleStateTest {
    private val storage = SharedStorage()
    private val store = SettingsStore(storage, SettingsLog { })

    @Disabled("fails today: a change between the first read and the subscription is missed (review I-1)")
    @Test
    fun `a change made while the first state is being read is in the settled state`() {
        val table = ParkingTable("builder")
        var built: QuickRowInputs? = null
        val builder = thread(name = "builder") { built = QuickRowInputs(store, table) }
        assertTrue(table.arrived.await(ParkingTable.WAIT_S, TimeUnit.SECONDS))
        store.set(SettingKeys.HUD_PAUSED, true)
        table.release.countDown()
        builder.join(ParkingTable.WAIT_S * 1000)
        assertEquals(true, store.get(SettingKeys.HUD_PAUSED))
        assertEquals(true, built?.state?.value?.paused, "the store says paused, the state says otherwise")
    }

    @Disabled("fails today: the listener reads, then publishes without a lock, so a slow one publishes old data")
    @Test
    fun `of two writers on different threads the settled state is the last stored value`() {
        val table = ParkingTable("writer-a")
        val inputs = QuickRowInputs(store, table)
        val first = thread(name = "writer-a") { store.set(SettingKeys.HUD_PAUSED, true) }
        assertTrue(table.arrived.await(ParkingTable.WAIT_S, TimeUnit.SECONDS))
        store.set(SettingKeys.HUD_PAUSED, false)
        table.release.countDown()
        first.join(ParkingTable.WAIT_S * 1000)
        assertEquals(false, store.get(SettingKeys.HUD_PAUSED))
        assertEquals(false, inputs.state.value.paused, "the store says not paused, the state says otherwise")
    }
}
