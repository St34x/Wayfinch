// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Duration

/**
 * T1.24i on `state/`: the hold is checked before the every-other-time `4410` rule (security N2), and the pure
 * state files import no OkHttp type (`LinkEvents` is the adapter in its own file).
 */
class LinkStatesHardeningTest {
    @Test
    fun `N2 a 4410 inside a hold after an immediate reconnect keeps the hold's atLeast`() {
        val f = StateFixture()
        val t0 = f.clock
        f.states.on(LinkEvent.Closed(HOLD))
        f.clock = t0.plusSeconds(60)
        assertEquals(Next.ReconnectNow, f.states.on(LinkEvent.Closed(SUPERSEDED)).next)
        f.clock = t0.plusSeconds(30)
        assertEquals(Next.Backoff(atLeast = Duration.ofSeconds(30)), f.states.on(LinkEvent.Closed(SUPERSEDED)).next)
        assertFalse(f.states.mayConnect())
    }

    @Test
    fun `the pure state files import no okhttp3 type, and LinkEvents does`() {
        val dir = File("src/main/kotlin/app/hudcompanion/hermeslink/link/state")
        val adapter = File(dir, "LinkEvents.kt")
        assertTrue(adapter.readLines().any { it.startsWith("import okhttp3.") }, "positive control: ${adapter.path}")
        val hits =
            PURE.flatMap { name ->
                val file = File(dir, name)
                assertTrue(file.isFile, "missing ${file.path}")
                file.readLines().filter { "okhttp3" in it && it.trimStart().startsWith("import") }.map { "$name: $it" }
            }
        assertEquals(emptyList<String>(), hits)
    }

    private companion object {
        const val HOLD = 4409
        const val SUPERSEDED = 4410
        val PURE = listOf("LinkEvent.kt", "LinkCodes.kt", "LinkState.kt", "LinkStates.kt")
    }
}
