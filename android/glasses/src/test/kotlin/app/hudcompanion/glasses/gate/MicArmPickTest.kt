// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * T1.461: one collect of the mic hears ONE arm: the left as soon as it sends, the right only after it sent for
 * [MicTap.ARM_FALLBACK_MS] with no left packet, and the chosen arm stays for the whole collect (never both mixed).
 */
class MicArmPickTest {
    private var now = 0L
    private val tap = MicTap(clock = { now }) { true }
    private val heard = mutableListOf<String>()
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @AfterEach
    fun end() = scope.cancel()

    private fun collect(): Job = scope.launch { tap.packets().collect { heard += String(it) } }

    private fun send(
        arm: String,
        text: String,
    ) = tap.packet(text.toByteArray(), arm)

    @Test
    fun `both arms streaming the same packets - only the left copies reach the decoder`() {
        collect()
        for (n in 1..40) {
            now += 50
            send("R", "p$n") // the right arm's copy may even come first
            send("L", "p$n")
        }
        assertEquals((1..40).map { "p$it" }, heard)
        assertEquals(40L, tap.accepted)
        assertEquals(40L, tap.dropped)
    }

    @Test
    fun `a silent left arm - the right arm becomes the source after 1 s and stays it`() {
        collect()
        for (n in 1..19) {
            send("R", "r$n")
            now += 50
        }
        assertEquals(emptyList<String>(), heard, "less than 1 s of right-only audio")
        send("R", "r20") // 950 ms after the first right packet
        now += 50
        send("R", "r21") // 1000 ms: the right arm is the source now
        send("L", "late left") // never mixed into the right arm's stream
        send("R", "r22")
        assertEquals(listOf("r21", "r22"), heard)
    }

    @Test
    fun `a new collect chooses again`() {
        val first = collect()
        repeat(21) {
            send("R", "r")
            now += 50
        }
        first.cancel()
        heard.clear()
        collect()
        send("L", "left")
        send("R", "right")
        assertEquals(listOf("left"), heard)
    }
}
