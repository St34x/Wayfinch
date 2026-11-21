// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.g2driver.sgcs.G2
import app.hudcompanion.glasses.port.Arm
import app.hudcompanion.glasses.port.EventMapping
import app.hudcompanion.glasses.port.G2GlassesPort
import app.hudcompanion.glasses.port.GlassesEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Hunk H5 end to end: hub notifications (`OS_NOTIFY_EVENT_TO_APP`, cmd 2, the sys event in field 13 / 3) go into the
 * real vendored driver, which calls `Bridge.sendSysEvent` after its 250 ms debounce; the port turns them into events.
 */
class SysEventDriverRunTest {
    private val driver = G2()
    private val seen = CopyOnWriteArrayList<GlassesEvent>()
    private lateinit var port: G2GlassesPort

    @BeforeEach
    fun build() {
        TestHooks.reset()
        DeviceStore.apply("glasses", "connected", true)
        DeviceStore.apply("glasses", "fullyBooted", true) // no notification-session restart from the first event
        val text = G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) { FakeTextDriver() }
        port = G2GlassesPort(text, CoroutineScope(Dispatchers.Unconfined))
        CoroutineScope(Dispatchers.Unconfined).launch { port.events.collect { seen += it } }
        TestHooks.logLines.clear()
    }

    @AfterEach
    fun restore() {
        port.release()
        DeviceStore.apply("glasses", "fullyBooted", false)
        TestHooks.reset()
    }

    /** One hub notification through the driver's private handler, with the debounce reset unless [debounced]. */
    private fun deliver(
        sys: ByteArray,
        debounced: Boolean = false,
    ) {
        if (!debounced) {
            val last = G2::class.java.getDeclaredField("lastClickTimestamp")
            last.isAccessible = true
            last.set(driver, null)
        }
        val payload = varint(1, 2) + bytes(13, bytes(3, sys))
        G2::class.java
            .getDeclaredMethod("handleEvenHubResponse", ByteArray::class.java)
            .apply { isAccessible = true }
            .invoke(driver, payload)
    }

    @Test
    fun `S42 run-4 ring hold and release and the temple holds reach the port as typed events`() {
        deliver(varint(1, 9) + varint(2, 2))
        deliver(varint(1, 10) + varint(2, 2))
        deliver(varint(1, 9) + varint(2, 1))
        deliver(varint(1, 9) + varint(2, 3))
        val arms = listOf(Arm.RING, Arm.TEMPLE_1, Arm.TEMPLE_3)
        assertEquals(arms.map { GlassesEvent.LongPress(it) }, seen.toList())
    }

    @Test
    fun `SAT-R1-R-08 a ring hold leaves no payload hex in our log, only the driver's event line`() {
        deliver(varint(1, 9) + varint(2, 2))
        val lines = TestHooks.logLines.toList()
        assertTrue(lines.none { "1A04" in it || "0809" in it }, "$lines")
        assertTrue(lines.none { it == EventMapping.HOLD_DROPPED }, "$lines")
    }

    @Test
    fun `malformed sys events give no event, a hold without a usable source gives one fixed line`() {
        deliver(varint(1, 9)) // no source
        deliver(varint(1, 9) + bytes(2, byteArrayOf(2))) // source in the wrong wire type
        deliver(varint(1, 9) + varint(2, -1L)) // ten-byte negative source
        deliver(varint(1, 9) + varint(2, 4))
        deliver(varint(1, 10)) // release alone
        assertEquals(emptyList<GlassesEvent>(), seen.toList())
        assertEquals(4, TestHooks.logLines.count { it == EventMapping.HOLD_DROPPED })
    }

    @Test
    fun `an oversized sys event still decodes its hold, a truncated outer frame gives nothing`() {
        deliver(varint(1, 9) + varint(2, 2) + bytes(5, ByteArray(OVERSIZED)))
        assertEquals(listOf(GlassesEvent.LongPress(Arm.RING)), seen.toList())
        seen.clear()
        val payload = varint(1, 2) + byteArrayOf(0x6A, 0x06, 0x1A, 0x04, 0x08) // field 13 claims more bytes than sent
        G2::class.java
            .getDeclaredMethod("handleEvenHubResponse", ByteArray::class.java)
            .apply { isAccessible = true }
            .invoke(driver, payload)
        assertEquals(emptyList<GlassesEvent>(), seen.toList())
    }

    @Test
    fun `SAT-R1-R-05 twenty ring holds inside one second give at most four events (driver debounce)`() {
        repeat(HOLDS) { deliver(varint(1, 9) + varint(2, 2), debounced = true) }
        assertTrue(seen.size in 1..MAX_PER_SECOND, "events: ${seen.size}")
    }

    private companion object {
        const val OVERSIZED = 4096
        const val HOLDS = 20
        const val MAX_PER_SECOND = 4

        fun raw(value: Long): ByteArray {
            val out = ByteArrayOutputStream()
            var v = value
            while (v and 0x7FL.inv() != 0L) {
                out.write(((v and 0x7F) or 0x80).toInt())
                v = v ushr 7
            }
            out.write(v.toInt())
            return out.toByteArray()
        }

        fun varint(
            field: Int,
            value: Long,
        ): ByteArray = raw((field shl 3).toLong()) + raw(value)

        fun varint(
            field: Int,
            value: Int,
        ): ByteArray = varint(field, value.toLong())

        fun bytes(
            field: Int,
            body: ByteArray,
        ): ByteArray = raw(((field shl 3) or 2).toLong()) + raw(body.size.toLong()) + body
    }
}
