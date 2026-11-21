// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The mic tap (T1.443, C1): a packet is kept only while a collector has armed the tap and the adapter owns the hooks;
 * every other packet is dropped at once (counted, never buffered). `accepted` counts only audio that reached a
 * collector's buffer.
 */
class MicTapTest {
    private var owns = true
    private val tap = MicTap { owns }
    private val seen = CopyOnWriteArrayList<ByteArray>()
    private val jobs = mutableListOf<Job>()

    @AfterEach
    fun stop() = jobs.forEach { it.cancel() }

    private fun packet(index: Int) = ByteArray(PACKET) { (index + it).toByte() }

    private fun collect(into: MutableList<ByteArray> = seen): Job =
        CoroutineScope(Dispatchers.Unconfined).launch { tap.packets().collect { into += it } }.also { jobs += it }

    @Test
    fun `Given nobody collects, When packets arrive, Then nothing is buffered or emitted and each is dropped`() {
        repeat(3) { tap.packet(packet(it)) }
        assertEquals(0L, tap.accepted)
        assertEquals(3L, tap.dropped)
        collect()
        assertEquals(emptyList<ByteArray>(), seen.toList(), "a packet from before the collect came out of a buffer")
    }

    @Test
    fun `Given a collector, When 10 packets arrive, Then 10 equal arrays come out in order`() {
        collect()
        repeat(10) { tap.packet(packet(it)) }
        assertEquals(10, seen.size)
        seen.forEachIndexed { index, bytes -> assertTrue(packet(index).contentEquals(bytes), "packet $index") }
        assertEquals(10L, tap.accepted)
        assertEquals(0L, tap.dropped)
    }

    @Test
    fun `When the collector is cancelled, Then the tap is disarmed and the next packet is dropped`() {
        val job = collect()
        tap.packet(packet(0))
        job.cancel()
        tap.packet(packet(1))
        assertEquals(1, seen.size)
        assertEquals(1L, tap.accepted)
        assertEquals(1L, tap.dropped)
        collect()
        assertEquals(1, seen.size, "the dropped packet came back on a new collect")
    }

    @Test
    fun `Given a collector but hooks no longer owned, Then the packet is dropped and not counted accepted`() {
        collect()
        owns = false
        tap.packet(packet(0))
        assertEquals(emptyList<ByteArray>(), seen.toList())
        assertEquals(0L, tap.accepted, "a refused packet counted as accepted audio")
        assertEquals(1L, tap.dropped)
        owns = true
        tap.packet(packet(1))
        assertEquals(1, seen.size)
        assertEquals(1L, tap.accepted)
    }

    @Test
    fun `an empty packet and one over the driver's 200 byte cap are dropped, 200 and 40 bytes pass`() {
        collect()
        tap.packet(ByteArray(0))
        tap.packet(ByteArray(MicTap.MAX_PACKET + 1))
        assertEquals(0L, tap.accepted)
        assertEquals(2L, tap.dropped)
        tap.packet(ByteArray(40))
        tap.packet(ByteArray(200))
        assertEquals(listOf(40, 200), seen.map { it.size })
        assertEquals(2L, tap.accepted)
    }

    @Test
    fun `the emitted array is a copy, the driver's array can change afterwards`() {
        collect()
        val original = packet(7)
        tap.packet(original)
        original.fill(0)
        assertNotSame(original, seen.single())
        assertTrue(packet(7).contentEquals(seen.single()), "the collector saw the driver's later writes")
    }

    @Test
    fun `a second collector while one is armed gets nothing and does not take the first one's audio`() {
        val first = collect()
        val second = CopyOnWriteArrayList<ByteArray>()
        val job = collect(second)
        tap.packet(packet(0))
        assertEquals(1, seen.size)
        assertEquals(0, second.size)
        assertTrue(job.isCompleted, "the second collect should end at once")
        first.cancel()
        collect(second)
        tap.packet(packet(1))
        assertEquals(1, second.size, "after the first collector ended a new one arms")
    }

    @Test
    fun `a slow collector keeps the newest 64 packets, the oldest go first`() {
        val release = CompletableDeferred<Unit>()
        var first = true
        jobs +=
            CoroutineScope(Dispatchers.Unconfined).launch {
                tap.packets().collect {
                    if (first) {
                        first = false
                        release.await()
                    }
                    seen += it
                }
            }
        repeat(MicTap.BUFFER + 36) { tap.packet(packet(it)) }
        release.complete(Unit)
        assertEquals(MicTap.BUFFER + 1, seen.size)
        assertTrue(packet(0).contentEquals(seen.first()), "the packet the collector already held is delivered")
        assertTrue(packet(MicTap.BUFFER + 35).contentEquals(seen.last()), "the newest packet was dropped")
    }

    @Test
    fun `close ends the collector, drops later packets and refuses a new collect`() {
        val job = collect()
        tap.packet(packet(0))
        tap.close()
        assertTrue(job.isCompleted)
        tap.packet(packet(1))
        assertEquals(1, seen.size)
        val later = collect()
        tap.packet(packet(2))
        assertEquals(1, seen.size)
        assertTrue(later.isCompleted)
        assertFalse(tap.accepted > 1L, "accepted counts audio after close")
        assertEquals(2L, tap.dropped)
    }

    private companion object {
        const val PACKET = 200
    }
}
