// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.Random
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** [SeqFloor.handOff] with a hand-off that always succeeds: the floor it saw, or null when [n] was taken. */
private fun SeqFloor.claim(n: Long): Long? {
    var before: Long? = null
    handOff(n) { true.also { before = seq } }
    return before
}

/** The floor claim under many threads: one winner for a `seq`, and the winners form one rising chain. */
class SeqFloorConcurrencyTest {
    private val pool = Executors.newFixedThreadPool(THREADS)

    private fun <T> runAll(tasks: List<() -> T>): List<T> {
        val barrier = CyclicBarrier(tasks.size)
        val futures =
            try {
                tasks.map { task ->
                    pool.submit<T> {
                        barrier.await(WAIT_SECONDS, TimeUnit.SECONDS)
                        task()
                    }
                }
            } finally {
                pool.shutdown()
            }
        return futures.map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }
    }

    @Test
    fun `sixteen threads claiming one seq - exactly one gets it, the floor is that seq`() {
        val floor = SeqFloor(START)
        val claims = runAll(List(THREADS) { { floor.claim(START + 1) } })
        assertEquals(listOf<Long?>(START), claims.filterNotNull(), "one winner, who saw the old floor")
        assertEquals(THREADS - 1, claims.count { it == null })
        assertEquals(START + 1, floor.seq)
        assertNull(floor.claim(START + 1), "the seq is taken")
    }

    @Test
    fun `claims of shuffled seqs by many threads form a chain - each winner saw the previous winner's seq`() {
        val floor = SeqFloor(0)
        val order = (1L..SEQS).shuffled(Random(SEED))
        val chunks = order.chunked(SEQS.toInt() / THREADS)
        val tasks = chunks.map { chunk -> { chunk.mapNotNull { seq -> floor.claim(seq)?.let { seq to it } } } }
        val wins = runAll(tasks).flatten()
        val byTime = wins.sortedBy { it.first }
        assertEquals(0L, byTime.first().second, "the lowest winner saw the initial floor")
        byTime.zipWithNext().forEach { (a, b) -> assertEquals(a.first, b.second, "winner ${b.first} saw ${b.second}") }
        assertEquals(SEQS, floor.seq, "the highest seq was claimed, so the floor ends there")
        assertEquals(SEQS, byTime.last().first)
    }

    private companion object {
        const val THREADS = 16
        const val START = 41L
        const val SEQS = 4_000L
        const val SEED = 24L
        const val WAIT_SECONDS = 20L
    }
}
