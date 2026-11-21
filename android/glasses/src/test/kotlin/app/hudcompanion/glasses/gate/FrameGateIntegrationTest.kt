// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import android.content.Context
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.WidgetHooks
import app.hudcompanion.glasses.InitialHooks
import app.hudcompanion.glasses.text.Notifier
import app.hudcompanion.glasses.text.TestHooks
import app.hudcompanion.glasses.text.Wire
import app.hudcompanion.glasses.text.log.GlassesLog
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The real guard installed in the driver's frame hook: listed commands build packets, everything else builds none.
 * Inbound `0x1F` through the real driver's `handleNotifyData` into [LayoutProbe] (security review of the 0x1F rows,
 * SEC-WL-5 and SEC-WL-7): no `Unhandled service` hex line, and a frame out of bounds is refused with its byte count.
 */
class FrameGateIntegrationTest {
    /** The driver's log lines and the probe's lines, in order. */
    private val logged = CopyOnWriteArrayList<String>()

    /** First touch before any assignment, so [InitialHooks] captures the driver's default and not this test's gate. */
    @BeforeEach
    fun capture() = InitialHooks.restore()

    @AfterEach
    fun reset() {
        WidgetHooks.layout = null
        TestHooks.reset()
    }

    /** Each payload as one `0x1F` notification from the right arm through the driver; the lines logged after it. */
    private fun inbound(vararg payloads: ByteArray): List<String> {
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = TestHooks.context

                override fun log(message: String) {
                    logged += message
                }
            }
        val notifier = Notifier()
        logged.clear()
        WidgetHooks.layout = LayoutProbe(GlassesLog { logged += it })
        payloads.forEach { notifier.feed(Wire.packet(it, service = LayoutFrames.SERVICE)) }
        return logged.toList()
    }

    private fun hex(payload: ByteArray): String =
        payload.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0').uppercase() }

    /** An info answer (cmd 1, magic 0x2A) whose field 4 is [inner]. */
    private fun info(inner: ByteArray): ByteArray =
        Wire.intField(1, 1) + Wire.intField(2, 0x2A) + Wire.lenField(4, inner)

    private fun text(length: Int): ByteArray = ByteArray(length) { 0x31 }

    private fun buildPackets(
        serviceId: Int,
        payload: ByteArray,
    ): List<*> {
        val cls = Class.forName("app.hudcompanion.g2driver.sgcs.G2SendManager")
        val manager = cls.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        val method =
            cls.getDeclaredMethod("buildPackets", java.lang.Byte.TYPE, ByteArray::class.java, java.lang.Boolean.TYPE)
        method.isAccessible = true
        return method.invoke(manager, serviceId.toByte(), payload, false) as List<*>
    }

    private fun frame(command: Int): ByteArray =
        if (command < 0x80) {
            byteArrayOf(0x08, command.toByte())
        } else {
            byteArrayOf(0x08, (command and 0x7F or 0x80).toByte(), (command shr 7).toByte())
        }

    /** The mic row passes only with the mic payload (field 2, field 18 = `08 00`), every other row on its command. */
    private fun rowFrame(
        service: Int,
        command: Int,
    ): ByteArray {
        val mic = byteArrayOf(0x10, 0x00, 0x92.toByte(), 0x01, 0x02, 0x08, 0x00)
        val levelFifty = byteArrayOf(0x10, 0x05, 0x1A, 0x04, 0x0A, 0x02, 0x10, 0x32) // T1.462: one setting
        return when {
            service == 0xE0 && command == 15 -> frame(command) + mic
            service == 0x07 -> nativeAi.getValue(command)
            (service to command) in widget -> widget.getValue(service to command)
            service == 0x09 && command == 1 -> frame(command) + levelFifty
            else -> frame(command)
        }
    }

    /** The widget rows pass only byte-exact (`WidgetRow`): the frames the widget run builds. */
    private val widget =
        mapOf(
            (0x01 to 2) to WidgetFrames.prelude(),
            (0x01 to 4) to WidgetFrames.ack4(0x2C, 1),
            (0x0C to 2) to WidgetFrames.list(0x2A),
            (0x1F to 0) to LayoutFrames.info(0x2A),
        )

    /** The Even AI rows pass only with their sub-message (`NativeAiRow`): one codec frame per command. */
    private val nativeAi =
        mapOf(
            1 to NativeAiFrames.enter(1),
            2 to NativeAiFrames.vadEnd(1),
            3 to NativeAiFrames.ask(1, "a"),
            4 to NativeAiFrames.analyse(1),
            5 to NativeAiFrames.replyChunk(1, "a".toByteArray()),
            7 to NativeAiFrames.prompt(1, NativeAiPrompt.NETWORK_ERR),
            9 to NativeAiFrames.heartbeat(1, 1),
        )

    @Test
    fun `the guard lets the listed commands through and blocks every forbidden class`() {
        val guard = FrameGuard()
        DriverHooks.gate = DriverHooks.FrameGate { id, payload -> guard.decide(id, payload).allowed }
        for ((service, commands) in FrameGuard.ALLOWED) {
            for (command in commands) {
                val packets = buildPackets(service, rowFrame(service, command))
                assertFalse(packets.isEmpty(), "allowed svc=$service cmd=$command")
            }
        }
        val blocked =
            listOf(0x80 to 6, 0x09 to 1, 0xE0 to 15, 0xE0 to 19, 0x01 to 1, 0x07 to 1, 0x03 to 1, 0x07 to 10) +
                listOf(0x04 to 1, 0x08 to 1, 0x81 to 1, 0xC4 to 0, 0xC5 to 0, 0x10 to 1, 0x0D to 0, 0x0C to 2) +
                listOf(0x55 to 1, 0x80 to 99, 0xE0 to 1, 0x07 to 6, 0x1F to 0, 0x1F to 2, 0x1F to 5)
        for ((service, command) in blocked) {
            assertTrue(buildPackets(service, frame(command)).isEmpty(), "blocked svc=$service cmd=$command")
        }
    }

    @Test
    fun `a 0x1F answer through the driver reaches the probe and leaves no Unhandled service line and no hex`() {
        val answer = info(Wire.intField(1, 1) + Wire.lenField(2, text(1)) + Wire.lenField(3, text(1)))
        val lines = inbound(answer)
        assertEquals(listOf("layout: rx unexpected cmd=1 bytes=${answer.size}"), lines)
        assertFalse(lines.any { "Unhandled service" in it }, lines.toString())
        assertFalse(lines.any { hex(answer.copyOf(8)) in it.uppercase().filter(Char::isLetterOrDigit) }, "$lines")
    }

    @Test
    fun `an inbound 0x1F frame over 96 bytes, unreadable, repeated, or with a long version or hash is refused`() {
        val padded = Wire.intField(1, 3) + Wire.intField(2, 0x2A) + Wire.lenField(6, ByteArray(91))
        val refused =
            mapOf(
                "97 bytes" to padded,
                "wire type 5" to Wire.hex("08 01 10 2A 25 00 00 00 00"),
                "cut short" to Wire.hex("08 01 10 2A 22 05 08 01"),
                "field 1 twice" to Wire.hex("08 01 08 01 10 2A 22 00"),
                "field 4 twice" to info(ByteArray(0)) + Wire.lenField(4, ByteArray(0)),
                "version twice" to info(Wire.lenField(2, text(1)) + Wire.lenField(2, text(1))),
                "version 16 bytes" to info(Wire.intField(1, 1) + Wire.lenField(2, text(16))),
                "hash 32 bytes" to info(Wire.intField(1, 1) + Wire.lenField(3, text(32))),
            )
        for ((what, payload) in refused) {
            assertNull(LayoutFrames.reply(payload), "$what is never read as an answer")
            assertEquals(listOf("layout: rx bad bytes=${payload.size}"), inbound(payload), what)
        }
    }

    @Test
    fun `an inbound 0x1F frame of 96 bytes, a version of 15 and a hash of 31 bytes are read`() {
        val padded = Wire.intField(1, 3) + Wire.intField(2, 0x2A) + Wire.lenField(6, ByteArray(90))
        assertEquals(listOf("layout: rx cmd=3 bytes=96"), inbound(padded))
        val longest = info(Wire.intField(1, 1) + Wire.lenField(2, text(15)) + Wire.lenField(3, text(31)))
        assertEquals(LayoutInfo(exists = 1, version = 15, hash = 31), LayoutFrames.reply(longest))
        assertEquals(listOf("layout: rx unexpected cmd=1 bytes=${longest.size}"), inbound(longest))
    }
}
