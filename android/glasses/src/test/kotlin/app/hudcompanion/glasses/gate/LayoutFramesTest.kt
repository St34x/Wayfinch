// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.WidgetHooks
import app.hudcompanion.glasses.text.link.LinkTimer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The read-only dashboard-layout info probe on service `0x1F` (row WIDGET-LAYOUT-PROBE): the request, the reply and
 * the gate row, against the reference bytes (even-g2-protocol `tests/test_g2_widgets.py:117, 137, 147-148`, its vendor
 * capture `tests/test_g2_device_settings.py:51`; the cmd 5 bytes are a frame of the reference encoder `build_file_data`
 * with a 20-byte layout file). The expected bytes are the reference hex, not the builder's output.
 */
class LayoutFramesTest {
    private val guard = FrameGuard()

    private fun bytes(text: String): ByteArray =
        text
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .map { it.toInt(16).toByte() }
            .toByteArray()

    private fun allowed(payload: ByteArray): Boolean = guard.decide(0x1F, payload).allowed

    @Test
    fun `the info request is the golden vector of the reference`() {
        assertEquals(bytes("08 00 10 2a 1a 02 08 01").toList(), LayoutFrames.info(0x2A).toList())
    }

    @Test
    fun `the info request is the payload of the vendor app's connect-time capture`() {
        val capture = bytes("aa 21 42 0a 01 01 1f 20 08 00 10 42 1a 02 08 01 6f e4")
        assertEquals(0x1F, capture[6].toInt())
        assertEquals(capture.copyOfRange(8, 16).toList(), LayoutFrames.info(0x42).toList())
    }

    @Test
    fun `the info reply is read to exists and the byte lengths of version and hash`() {
        val info = LayoutFrames.reply(bytes("08 01 10 01 22 08 08 01 12 01 31 1a 01 61"))
        assertEquals(LayoutInfo(exists = 1, version = 1, hash = 1), info)
        assertEquals("layout: exists=1 version=1 hash=1", info?.line())
    }

    @Test
    fun `a reply with no file has exists 0 and empty strings`() {
        val info = LayoutFrames.reply(bytes("08 01 10 07 22 00"))
        assertEquals("layout: exists=0 version=0 hash=0", info?.line())
    }

    @Test
    fun `a frame that is not an info reply is not read`() {
        assertNull(LayoutFrames.reply(bytes("08 00 10 2a 1a 02 08 01")), "cmd 0 is our request")
        assertNull(LayoutFrames.reply(bytes("08 03 10 2b 2a 02 08 00")), "cmd 3")
        assertNull(LayoutFrames.reply(bytes("08 01 10 01")), "no field 4")
        assertNull(LayoutFrames.reply(bytes("08 01 10 01 22 05 08")), "cut")
    }

    @Test
    fun `the gate admits the info request for every magic`() {
        for (magic in 0L..255L) assertTrue(allowed(LayoutFrames.info(magic)), "magic $magic")
        assertTrue(allowed(bytes("08 00 10 42 1a 02 08 01")))
        assertEquals("ALLOW svc=0x1F cmd=0 bytes=8", guard.decide(0x1F, bytes("08 00 10 2a 1a 02 08 01")).line)
    }

    @Test
    fun `the gate refuses the upgrade request and the file data`() {
        assertFalse(allowed(bytes("08 02 10 2b 2a 02 08 01")), "cmd 2")
        val file = "0a 01 31 12 01 61 18 01 20 00 3a 08 0a 06 08 00 10 01 18 02"
        assertFalse(allowed(bytes("08 05 10 2c 42 20 08 01 10 14 18 00 20 00 28 14 32 14 $file")), "cmd 5")
        assertFalse(LayoutRow.admits(0x1F, 2, bytes("08 02 10 2b 2a 02 08 01")), "cmd 2 by the row alone")
        assertFalse(LayoutRow.admits(0x1F, 5, bytes("08 05 10 2c 42 20 08 01 10 14 18 00 20 00 28 14 32 14 $file")))
    }

    @Test
    fun `the gate refuses every one-byte change of the request except the magic`() {
        val good = bytes("08 00 10 2a 1a 02 08 01")
        val magicAt = 3 // the byte m
        for (index in good.indices) {
            if (index == magicAt) continue
            for (delta in 1..255) {
                val changed = good.copyOf().also { it[index] = (it[index] + delta).toByte() }
                assertFalse(allowed(changed), "byte $index + $delta")
            }
        }
    }

    @Test
    fun `the gate refuses a longer request, a shorter one and the glasses-side commands`() {
        assertFalse(allowed(bytes("08 00 10 2a 1a 02 08 01 00")))
        assertFalse(allowed(bytes("08 00 10 2a 1a 02 08 01 1a 02 08 01")))
        assertFalse(allowed(bytes("08 00 10 2a 1a 03 08 01 00")))
        assertFalse(allowed(bytes("08 00 10 2a 1a 02 08")))
        assertFalse(allowed(bytes("08 00 10 2a")))
        assertFalse(allowed(bytes("08 00 10 80 02 1a 02 08 01")), "magic 256")
        for (command in listOf(1, 3, 4, 6, 7)) {
            assertFalse(allowed(bytes("08 0$command 10 2a 1a 02 08 01")), "cmd $command")
        }
        assertEquals(setOf(0), FrameGuard.ALLOWED[0x1F])
    }

    @Test
    fun `the probe logs one line per reply, never the strings or the bytes`() {
        val lines = mutableListOf<String>()
        val port = FakePort()
        val probe = LayoutProbe(log = { lines += it }, timer = FakeTimer()) { port }
        probe.connected()
        probe.frame(0x1F, bytes("08 01 10 2b 22 08 08 01 12 01 31 1a 01 61"), left = false)
        probe.frame(0x1F, bytes("08 06 10 01 3a 02 08 00"), left = true)
        assertEquals(listOf("layout: exists=1 version=1 hash=1", "layout: rx cmd=6 bytes=8"), lines)
        assertTrue(lines.none { "61" in it || "31" in it })
    }

    @Test
    fun `a connect asks each arm once on service 0x1F, each with its own magic`() {
        val port = FakePort()
        val probe = LayoutProbe(log = { }, timer = FakeTimer()) { port }
        probe.connected()
        probe.connected()
        probe.connected()
        assertEquals(
            listOf(
                "31 L ${bytes("08 00 10 2a 1a 02 08 01").toList()}",
                "31 R ${bytes("08 00 10 2b 1a 02 08 01").toList()}",
            ),
            port.sent,
        )
    }

    @Test
    fun `an arm with no answer is asked once more with a new magic, then logged, never in a loop`() {
        val lines = mutableListOf<String>()
        val port = FakePort()
        val timer = FakeTimer()
        val probe = LayoutProbe(log = { lines += it }, timer = timer) { port }
        probe.connected()
        assertEquals(listOf(3_000L, 3_000L), timer.delays)
        timer.fire()
        assertEquals(listOf("L 2a", "R 2b", "L 2c", "R 2d"), port.short())
        timer.fire()
        timer.fire()
        timer.fire()
        assertEquals(4, port.sent.size, "one retry per arm and no more")
        assertEquals(listOf("layout: no answer arm=L", "layout: no answer arm=R"), lines)
    }

    @Test
    fun `an arm that answered is not asked again, the other arm is`() {
        val port = FakePort()
        val timer = FakeTimer()
        val probe = LayoutProbe(log = { }, timer = timer) { port }
        probe.connected()
        probe.frame(0x1F, bytes("08 01 10 2a 22 00"), left = true)
        timer.fire()
        timer.fire()
        assertEquals(listOf("L 2a", "R 2b", "R 2c"), port.short())
    }

    @Test
    fun `nothing is sent before the connect, with no port, or after the link went down`() {
        val port = FakePort()
        val timer = FakeTimer()
        val probe = LayoutProbe(log = { }, timer = timer) { port }
        probe.frame(0x1F, bytes("08 01 10 2a 22 00"), left = true)
        timer.fire()
        assertTrue(port.sent.isEmpty(), "no send before the connect")
        LayoutProbe(log = { }, timer = timer) { null }.connected()
        assertTrue(timer.delays.isEmpty(), "no port, no ask and no timer")
        probe.connected()
        probe.down()
        timer.fire()
        assertEquals(listOf("L 2a", "R 2b"), port.short(), "the retry ends with the link")
    }

    @Test
    fun `every reconnect asks each arm once, and only once`() {
        val port = FakePort()
        val probe = LayoutProbe(log = { }, timer = FakeTimer()) { port }
        repeat(5) {
            probe.connected()
            probe.connected()
            probe.down()
        }
        assertEquals(10, port.sent.size)
        assertEquals(5, port.sent.count { it.startsWith("31 L ") })
    }

    @Test
    fun `an answer counts only with the outstanding magic from the asked arm`() {
        val lines = mutableListOf<String>()
        val port = FakePort()
        val probe = LayoutProbe(log = { lines += it }, timer = FakeTimer()) { port }
        probe.connected() // left 0x2a, right 0x2b
        probe.frame(0x1F, bytes("08 01 10 2b 22 00"), left = true) // the right arm's magic from the left arm
        probe.frame(0x1F, bytes("08 01 10 07 22 00"), left = false) // a magic nobody asked for
        probe.frame(0x1F, bytes("08 01 10 2a 22 00"), left = true)
        probe.frame(0x1F, bytes("08 01 10 2a 22 00"), left = true) // the same answer again
        assertEquals(
            listOf(
                "layout: rx unexpected cmd=1 bytes=6",
                "layout: rx unexpected cmd=1 bytes=6",
                "layout: exists=0 version=0 hash=0",
                "layout: rx unexpected cmd=1 bytes=6",
            ),
            lines,
        )
    }

    @Test
    fun `an answer before any request is unexpected`() {
        val lines = mutableListOf<String>()
        LayoutProbe(log = { lines += it }).frame(0x1F, bytes("08 01 10 2a 22 00"), left = false)
        assertEquals(listOf("layout: rx unexpected cmd=1 bytes=6"), lines)
    }

    @Test
    fun `no inbound 0x1F frame of the glasses sends a frame`() {
        val port = FakePort()
        val timer = FakeTimer()
        val probe = LayoutProbe(log = { }, timer = timer) { port }
        val inbound =
            listOf(
                "08 01 10 2a 22 08 08 01 12 01 31 1a 01 61",
                "08 01 10 2b 22 00",
                "08 01 10 07 22 00",
                "08 03 10 2b 2a 02 08 00",
                "08 04 10 2b 32 02 08 00",
                "08 06 10 2b 3a 02 08 00",
                "08 07 10 2b 42 02 08 00",
                "08 01 10 2a 22 05 08",
                "ff ff ff",
                "",
            )
        for (text in inbound) probe.frame(0x1F, bytes(text), left = true)
        assertTrue(port.sent.isEmpty(), "before the connect")
        probe.connected()
        for (text in inbound) {
            probe.frame(0x1F, bytes(text), left = true)
            probe.frame(0x1F, bytes(text), left = false)
        }
        assertEquals(listOf("L 2a", "R 2b"), port.short(), "the connect's two requests only")
    }

    @Test
    fun `the widget link asks the layout once per connect and routes 0x1F answers to the probe only`() {
        val writes = mutableListOf<String>()
        val asked = mutableListOf<Byte>()
        val port =
            object : WidgetPort {
                private var magic = 0x2A
                override val heartbeat: ByteArray get() = ByteArray(0)

                override fun nextMagic(): Int = magic++

                override fun write(
                    serviceId: Int,
                    payload: ByteArray,
                    left: Boolean,
                ) {
                    writes += "$serviceId ${if (left) "L" else "R"}"
                    if (serviceId == 0x1F) asked += payload[3]
                }
            }
        val lines = mutableListOf<String>()
        val choice = WidgetChoice(on = false, twelveHour = false, metric = false)
        val setup = WidgetSetup({ choice }, { lines += it }, FakeTimer(), { 0L }, ScreenRelease())
        val link = WidgetLink({ port }, { it.run() }, { true }, setup)
        try {
            link.install()
            assertTrue(writes.none { it.startsWith("31 ") }, "no request before the connect")
            link.connected()
            link.connected()
            assertEquals(listOf("31 L", "31 R"), writes.filter { it.startsWith("31 ") })
            val before = writes.size
            val answer = byteArrayOf(0x08, 0x01, 0x10, asked[0], 0x22, 0x00)
            WidgetHooks.inbound(0x1F.toByte(), answer, "L")
            WidgetHooks.inbound(0x1F.toByte(), bytes("08 07 10 2b 42 02 08 00"), "R")
            assertEquals(before, writes.size, "an answer sends nothing")
            assertTrue("layout: exists=0 version=0 hash=0" in lines, "$lines")
            assertTrue("layout: rx cmd=7 bytes=8" in lines, "$lines")
            link.down()
            link.connected()
            assertEquals(4, writes.count { it.startsWith("31 ") })
        } finally {
            WidgetHooks.layout = null
            WidgetHooks.sink = null
            DashboardWeather.changed = null
        }
    }

    @Test
    fun `the gate refuses the request with another sub value, a repeated or extra field, magic 256 or cut short`() {
        for (magic in listOf(0L, 127L, 128L, 255L)) assertTrue(allowed(LayoutFrames.info(magic)), "magic $magic")
        assertFalse(allowed(bytes("08 00 10 2a 1a 02 08 00")), "sub value 0")
        assertFalse(allowed(bytes("08 00 10 2a 1a 02 08 02")), "sub value 2")
        assertFalse(allowed(bytes("08 00 10 2a 1a 02 08 01 1a 02 08 01")), "a second sub-message")
        assertFalse(allowed(bytes("08 00 10 2a 1a 02 08 01 22 00")), "an extra field 4")
        assertFalse(allowed(bytes("08 00 10 2a 1a 02 08 01 00")), "a trailing byte")
        assertFalse(allowed(bytes("08 00 10 80 02 1a 02 08 01")), "magic 256")
        assertFalse(allowed(bytes("08 00 10 2a 1a 02 08")), "cut in the sub-message")
        assertFalse(allowed(bytes("08 00 10")), "cut in the magic")
        assertFalse(allowed(bytes("08 00")), "the command alone")
    }

    @Test
    fun `the gate refuses command 1, the glasses' info answer`() {
        assertFalse(allowed(bytes("08 01 10 2a 22 08 08 01 12 01 31 1a 01 61")))
        assertFalse(allowed(bytes("08 01 10 2a 1a 02 08 01")))
    }

    @Test
    fun `the gate refuses command 3, the glasses' upgrade answer`() {
        assertFalse(allowed(bytes("08 03 10 2b 2a 02 08 00")))
        assertFalse(allowed(bytes("08 03 10 2a 1a 02 08 01")))
    }

    @Test
    fun `the gate refuses command 4, a glasses-side step of the upload`() {
        assertFalse(allowed(bytes("08 04 10 2b 32 02 08 00")))
        assertFalse(allowed(bytes("08 04 10 2a 1a 02 08 01")))
    }

    @Test
    fun `the gate refuses command 6, a glasses-side step of the upload`() {
        assertFalse(allowed(bytes("08 06 10 2b 3a 02 08 00")))
        assertFalse(allowed(bytes("08 06 10 2a 1a 02 08 01")))
    }

    @Test
    fun `the gate refuses command 7, the glasses' upload result`() {
        assertFalse(allowed(bytes("08 07 10 2b 42 02 08 00")))
        assertFalse(allowed(bytes("08 07 10 2a 1a 02 08 01")))
    }

    /** A driver port that records every send as `<service> <L|R> <payload>` and counts magics up from 0x2A. */
    private class FakePort : WidgetPort {
        val sent = mutableListOf<String>()
        private var magic = 0x2A
        override val heartbeat: ByteArray get() = ByteArray(0)

        override fun nextMagic(): Int = magic++

        override fun write(
            serviceId: Int,
            payload: ByteArray,
            left: Boolean,
        ) {
            sent += "$serviceId ${if (left) "L" else "R"} ${payload.toList()}"
        }

        /** Each send as `<L|R> <magic hex>`, read from the info request's byte 3. */
        fun short(): List<String> =
            sent.map { line ->
                val values =
                    line
                        .substringAfter("[")
                        .substringBefore("]")
                        .split(", ")
                        .map { it.toInt() }
                "${line.split(" ")[1]} ${"%02x".format(values[3] and 0xFF)}"
            }
    }

    /** A timer that runs nothing until [fire], which runs the tasks due so far that were not cancelled. */
    private class FakeTimer : LinkTimer {
        val delays = mutableListOf<Long>()
        private val tasks = mutableListOf<Pair<() -> Unit, BooleanArray>>()

        override fun after(
            delayMs: Long,
            run: () -> Unit,
        ): () -> Unit {
            delays += delayMs
            val cancelled = BooleanArray(1)
            tasks += run to cancelled
            return { cancelled[0] = true }
        }

        fun fire() {
            val due = tasks.toList()
            tasks.clear()
            for ((run, cancelled) in due) if (!cancelled[0]) run()
        }
    }
}
