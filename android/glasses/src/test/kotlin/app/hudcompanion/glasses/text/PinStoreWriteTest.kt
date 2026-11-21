// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.content.SharedPreferences
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.text.pin.ArmPair
import app.hudcompanion.glasses.text.pin.PinStore
import app.hudcompanion.glasses.text.pin.PrefsPinStore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

/** Review S2 of T1.315b: the write side of the pin store (one edit, one commit) and what its result changes. */
class PinStoreWriteTest {
    private val pair = ArmPair(address(0x41), address(0x42))

    /** An address built at run time (no literal address in the test source). */
    private fun address(last: Int) = List(6) { if (it == 5) last.toString(16).uppercase() else "E2" }.joinToString(":")

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    /** Shared preferences that record every editor call; `commit` returns [commits]. */
    private class Recording(
        private val commits: Boolean,
    ) {
        val calls = mutableListOf<String>()

        private val editor: SharedPreferences.Editor =
            proxy(SharedPreferences.Editor::class.java) { self, method, args ->
                calls += (listOf(method) + args.map { "$it" }).joinToString(" ")
                when (method) {
                    "commit" -> commits
                    "apply" -> Unit
                    else -> self
                }
            }

        val prefs: SharedPreferences =
            proxy(SharedPreferences::class.java) { _, method, _ ->
                check(method == "edit") { "the store only edits here: $method" }
                calls += "edit"
                editor
            }

        private fun <T> proxy(
            type: Class<T>,
            handle: (Any, String, List<Any?>) -> Any?,
        ): T =
            checkNotNull(
                type.cast(
                    Proxy.newProxyInstance(javaClass.classLoader, arrayOf(type)) { self, method, args ->
                        handle(self, method.name, args?.toList().orEmpty())
                    },
                ),
            )
    }

    @Test
    fun `a write puts both keys in one edit and one commit, and returns the commit's result`() {
        for (commits in listOf(true, false)) {
            val store = Recording(commits)
            assertEquals(commits, PrefsPinStore { store.prefs }.write(pair))
            val left = "putString ${PrefsPinStore.LEFT} ${pair.left}"
            val right = "putString ${PrefsPinStore.RIGHT} ${pair.right}"
            assertEquals(listOf("edit", left, right, "commit"), store.calls)
        }
    }

    @Test
    fun `a clear removes both keys in one edit and one commit, and returns the commit's result`() {
        for (commits in listOf(true, false)) {
            val store = Recording(commits)
            assertEquals(commits, PrefsPinStore { store.prefs }.clear())
            val removes = listOf("remove ${PrefsPinStore.LEFT}", "remove ${PrefsPinStore.RIGHT}")
            assertEquals(listOf("edit") + removes + "commit", store.calls)
        }
    }

    @Test
    fun `a store that throws takes no write and no clear`() {
        val broken = PrefsPinStore { error("storage locked") }
        assertFalse(broken.write(pair))
        assertFalse(broken.clear())
    }

    private fun adapter(pins: MemoryPins) =
        G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links(pins)) { FakeTextDriver() }

    @Test
    fun `a pin the store did not take is an ERROR - one fixed line, no frame, and the next connect is refused`() {
        val refusing = MemoryPins().apply { refuses = true }
        val throwing =
            object : PinStore by MemoryPins() {
                override fun write(pair: ArmPair): Boolean = error("storage locked")
            }
        for (pins in listOf<PinStore>(refusing, throwing)) {
            TestHooks.reset()
            val driver = FakeTextDriver()
            val glasses = G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links(pins)) { driver }
            glasses.connect()
            checkNotNull(DriverHooks.listener).authDone()
            assertEquals(GlassesTextState.ERROR, glasses.state.value, "a failed pin write left the link up")
            glasses.showText("x")
            glasses.connect()
            val names = driver.names()
            assertEquals(listOf("connectBonded", "disconnect"), names, "a frame or a second connect after the bad pin")
            assertTrue(DriverHooks.linkClosed, "the veto is not up after the failed pin")
            assertEquals(GlassesTextState.ERROR, glasses.state.value)
            val own = TestHooks.logLines.filter { it.startsWith("glasses: ") && !it.startsWith(STATE_LINE) }
            assertEquals(listOf(G2GlassesText.PIN_NOT_STORED), own)
            val pair = TestHooks.bondedPair
            assertFalse(TestHooks.logLines.any { pair.left in it || pair.right in it }, "an address in the log")
        }
    }

    @Test
    fun `a stored pin is no line, and forget reports whether the store dropped the pin`() {
        val pins = MemoryPins()
        val glasses = adapter(pins)
        glasses.connect()
        checkNotNull(DriverHooks.listener).authDone()
        val own = TestHooks.logLines.filter { it.startsWith("glasses: ") && !it.startsWith(STATE_LINE) }
        assertEquals(emptyList<String>(), own, "the state lines aside (one per state change), no line of ours")
        assertTrue(glasses.forget())
        pins.refuses = true
        assertFalse(glasses.forget(), "a forget the store did not take looked done")
    }

    private companion object {
        /** The adapter's one line per state change (`AdapterState`), beside the lines these tests are about. */
        private const val STATE_LINE = "glasses: state "
    }
}
