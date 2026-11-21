// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.content.SharedPreferences
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.text.pin.ArmPair
import app.hudcompanion.glasses.text.pin.PinGuard
import app.hudcompanion.glasses.text.pin.PinRead
import app.hudcompanion.glasses.text.pin.PrefsPinStore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

/** SAT-PL-G7 (b): the pinned pair, its stability, fail closed on an unreadable store, and forget. */
class PinnedPairTest {
    private val bonded = TestHooks.bondedPair
    private val other = ArmPair(address(0x31), address(0x32))
    private var driver: FakeTextDriver? = null

    /** An address built at run time (no literal address in the test source). */
    private fun address(last: Int) = List(6) { if (it == 5) last.toString(16).uppercase() else "D4" }.joinToString(":")

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun adapter(pins: MemoryPins) =
        G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links(pins)) {
            FakeTextDriver().also { driver = it }
        }

    @Test
    fun `before a pin only the bonded pair of the attempt is admitted, and the first auth pins it`() {
        val store = MemoryPins()
        val guard = PinGuard(store)
        assertFalse(guard.admits(bonded.left), "nothing is admitted before a connect attempt")
        assertEquals(bonded, guard.target { bonded })
        assertTrue(guard.admits(bonded.left) && guard.admits(bonded.right))
        assertFalse(guard.admits(other.left) || guard.admits(null))
        guard.authCompleted()
        assertEquals(PinRead.Pinned(bonded), store.read())
        assertEquals(1, store.writes)
    }

    @Test
    fun `with a pin only its two addresses connect, whatever pair is bonded`() {
        val guard = PinGuard(MemoryPins(other))
        assertEquals(other, guard.target { bonded })
        assertTrue(guard.admits(other.left) && guard.admits(other.right))
        assertFalse(guard.admits(bonded.left) || guard.admits(bonded.right) || guard.admits(null))
    }

    @Test
    fun `a pin is never replaced by a later auth on another pair, only forget drops it`() {
        val store = MemoryPins()
        val guard = PinGuard(store)
        guard.target { other }
        store.write(bonded) // pinned meanwhile (an earlier connect completed auth)
        guard.authCompleted()
        assertEquals(PinRead.Pinned(bonded), store.read(), "the pin was replaced")
        assertEquals(1, store.writes)
        guard.forget()
        assertEquals(PinRead.None, store.read())
    }

    @Test
    fun `an unreadable store connects nothing, never reads as no pin yet, and is an error state`() {
        val store = MemoryPins().apply { broken = true }
        val guard = PinGuard(store)
        var asked = false
        assertEquals(null, guard.target { bonded.also { asked = true } })
        assertFalse(asked, "the bonded pair was used as if no pin existed")
        assertFalse(guard.admits(bonded.left))
        val glasses = adapter(store)
        glasses.connect()
        assertEquals(GlassesTextState.ERROR, glasses.state.value)
        assertEquals(emptyList<String>(), checkNotNull(driver).names(), "the driver was asked to connect")
    }

    /** Shared preferences that only read, from [values] (a reflective proxy: the android.jar class is a stub). */
    private fun prefs(values: Map<String, Any>): SharedPreferences =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            check(method.name == "getString") { "only reads" }
            values[args[0] as String] as String?
        } as SharedPreferences

    @Test
    fun `the preferences store reads both keys or neither - half-written, malformed or failing is unreadable`() {
        val left = PrefsPinStore.LEFT
        val right = PrefsPinStore.RIGHT
        val read = { values: Map<String, Any> -> PrefsPinStore { prefs(values) }.read() }
        assertEquals(PinRead.None, read(emptyMap()))
        assertEquals(PinRead.Pinned(other), read(mapOf(left to other.left, right to other.right)))
        assertEquals(PinRead.Unreadable, read(mapOf(left to other.left)), "half-written")
        assertEquals(PinRead.Unreadable, read(mapOf(left to other.left, right to "not an address")))
        assertEquals(PinRead.Unreadable, read(mapOf(left to other.left, right to 7)), "wrong type")
        assertEquals(PinRead.Unreadable, PrefsPinStore { error("storage locked") }.read())
    }

    @Test
    fun `the adapter connects the pinned pair, pins on READY, and forget clears the store`() {
        val pinned = MemoryPins(other)
        adapter(pinned).connect()
        assertEquals(other, checkNotNull(driver).connectedTo)
        val fresh = MemoryPins()
        val glasses = adapter(fresh)
        glasses.connect()
        assertEquals(bonded, checkNotNull(driver).connectedTo)
        checkNotNull(DriverHooks.listener).authDone()
        assertEquals(PinRead.Pinned(bonded), fresh.read())
        glasses.forget()
        assertEquals(PinRead.None, fresh.read())
    }
}
