// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.glasses.text.pin.ArmPair
import app.hudcompanion.glasses.text.pin.PinGuard
import app.hudcompanion.glasses.text.pin.PinRead
import app.hudcompanion.glasses.text.pin.PinStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** d7 (sec-N1, sec3-N1): `authCompleted` and `forget` cannot interleave, so a forget during auth leaves no pin. */
class PinGuardRaceTest {
    /** An address built at run time (no literal address in the test source). */
    private fun address(last: Int) = List(6) { if (it == 5) last.toString(16).uppercase() else "B6" }.joinToString(":")

    /** A store whose first `read()` on the auth thread signals [inside], then waits [HOLD_MS] (probe Pf of sec3). */
    private class SlowFirstRead(
        val inside: CountDownLatch,
        val pins: MemoryPins = MemoryPins(),
    ) : PinStore by pins {
        private val waited = AtomicBoolean(false)

        override fun read(): PinRead {
            val read = pins.read()
            if (Thread.currentThread().name == AUTH && waited.compareAndSet(false, true)) {
                inside.countDown()
                Thread.sleep(HOLD_MS)
            }
            return read
        }
    }

    @Test
    fun `a forget that runs while auth reads the store leaves no pin and returns true`() {
        val inside = CountDownLatch(1)
        val store = SlowFirstRead(inside)
        val guard = PinGuard(store)
        val pair = ArmPair(address(0x51), address(0x52))
        guard.target { pair }
        val auth = thread(name = AUTH) { guard.authCompleted() }
        assertTrue(inside.await(WAIT_S, TimeUnit.SECONDS))
        val forgot = AtomicReference<Boolean>()
        val forget = thread { forgot.set(guard.forget()) }
        auth.join(WAIT_S * MS_PER_S)
        forget.join(WAIT_S * MS_PER_S)
        assertEquals(true, forgot.get())
        assertEquals(PinRead.None, store.read(), "auth stored its pin after forget() returned")
    }

    private companion object {
        const val AUTH = "auth-thread"
        const val HOLD_MS = 300L
        const val WAIT_S = 5L
        const val MS_PER_S = 1000L
    }
}
