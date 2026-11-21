// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.sgcs.G2
import app.hudcompanion.glasses.gate.WidgetChoice
import app.hudcompanion.glasses.gate.WidgetEntries
import app.hudcompanion.glasses.text.link.LinkTimer
import app.hudcompanion.glasses.text.log.GlassesLog
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

/** A timer the test moves by hand: [advance] runs every task that falls due, in time order, on the test thread. */
internal class ManualTimer : LinkTimer {
    private class Task(
        val at: Long,
        val order: Int,
        val run: () -> Unit,
    ) {
        var cancelled = false
    }

    var now = 0L
        private set
    private var count = 0
    private val tasks = mutableListOf<Task>()

    override fun after(
        delayMs: Long,
        run: () -> Unit,
    ): () -> Unit {
        val task = Task(now + delayMs, count++, run)
        tasks += task
        return { task.cancelled = true }
    }

    fun advance(ms: Long) {
        val end = now + ms
        while (true) {
            val next = tasks.filter { !it.cancelled && it.at <= end }.minWithOrNull(compareBy({ it.at }, { it.order }))
            if (next == null) break
            tasks.remove(next)
            now = next.at
            next.run()
        }
        now = end
    }
}

/** Runs every task on the calling thread: the driver's BLE write thread, made synchronous for the widget tests. */
internal class InlineExecutor : AbstractExecutorService() {
    override fun execute(command: Runnable) = command.run()

    override fun shutdown() = Unit

    override fun shutdownNow(): MutableList<Runnable> = mutableListOf()

    override fun isShutdown(): Boolean = false

    override fun isTerminated(): Boolean = false

    override fun awaitTermination(
        timeout: Long,
        unit: TimeUnit,
    ): Boolean = true
}

/** One frame that reached one arm of the fake GATT: service id, field-1 command, magic (field 2) and payload. */
internal class ArmFrame(
    val service: Int,
    val command: Int,
    val magic: Long?,
    val payload: ByteArray,
) {
    val hex: String get() = payload.joinToString(" ") { "%02X".format(it) }
}

/**
 * The fake glasses peer of the widget tests: the real `G2` driver over a fake GATT behind the adapter's real gate
 * and screen latch, with a hand-moved widget timer. It records the frames per arm after the gate and answers each
 * `0x01` / `0x0C` command 2 on the right arm through the driver's own notify handler: [reply] gives the result code
 * (0 = ok, n = nack n) or null (silent). [answersAuth] false: the arms never answer auth and the adapter's link timer
 * is the same hand-moved timer, so the 6 s auth soft wait passes in [run]. Nothing here is the operator's glasses.
 */
internal class WidgetPeer(
    val entries: WidgetEntries = WidgetEntries(),
    answersAuth: Boolean = true,
    choice: () -> WidgetChoice = { WidgetChoice.DEFAULT },
) {
    val timer = ManualTimer()
    lateinit var rig: DriverRig
    var reply: (service: Int, magic: Long) -> Long? = { _, _ -> 0L }
    private val answered = mutableSetOf<Int>()

    val glasses: G2GlassesText =
        G2GlassesText(TestHooks.context, TestHooks.direct, links(choice, answersAuth)) {
            RigDriver(
                DriverRig().also { built ->
                    rig = built.also { it.setField(WRITER, InlineExecutor()) }
                    built.answersAuth = answersAuth
                },
            )
        }

    private fun links(
        choice: () -> WidgetChoice,
        answersAuth: Boolean,
    ): Links {
        val log = GlassesLog { TestHooks.logLines += it }
        val pins = MemoryPins()
        if (answersAuth) return Links(pins, log, widget = choice, widgetTimer = timer, widgetEntries = entries)
        return Links(pins, log, timer = timer, clock = { timer.now }, widget = choice, widgetEntries = entries)
    }

    /** The adapter's connect: the driver's auth sequence, both arms answer auth (S0 of the widget run). */
    fun connect() = glasses.connect()

    /** Moves the widget timer [ms] in steps of [STEP_MS], answering what reached the right arm after each step. */
    fun run(ms: Long) {
        var left = ms
        while (left > 0) {
            val step = minOf(STEP_MS, left)
            timer.advance(step)
            answer()
            left -= step
        }
    }

    fun frames(left: Boolean): List<ArmFrame> =
        rig.armPackets(left).filter { it[SERIAL] == 1.toByte() }.map { packet ->
            val length = packet[LENGTH].toInt() and BYTE
            val payload = packet.copyOfRange(PAYLOAD, PAYLOAD + length - CRC)
            val fields = WidgetWire.fields(payload)
            ArmFrame(packet[SERVICE].toInt() and BYTE, fields[1]?.toInt() ?: -1, fields[2], payload)
        }

    /** The frames of the right arm on `0x01` and `0x0C` (the dashboard and the quick list). */
    fun widgetFrames(left: Boolean = false): List<ArmFrame> =
        frames(left).filter { it.service == DASH || it.service == LIST }

    /** The hub heartbeats (`0xE0:12`) that reached the right arm. */
    fun heartbeats(): Int = frames(false).count { it.service == HUB && it.command == HEARTBEAT }

    private fun answer() {
        frames(false).forEachIndexed { index, frame ->
            val asked = (frame.service == DASH || frame.service == LIST) && frame.command == RECEIVE
            val magic = frame.magic
            if (asked && magic != null && answered.add(index)) {
                reply(frame.service, magic)?.let { feed(frame.service, WidgetWire.ack(frame.service, magic, it)) }
            }
        }
    }

    /** One inbound notification of [service] from arm "L" or "R", through the driver's own `handleNotifyData`. */
    fun feed(
        service: Int,
        payload: ByteArray,
        source: String = "R",
    ) {
        val handle =
            G2::class.java
                .getDeclaredMethod("handleNotifyData", ByteArray::class.java, String::class.java)
                .apply { isAccessible = true }
        try {
            handle.invoke(rig.g2, Wire.packet(payload, service = service), source)
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    }

    /** An inbound `0x01` command 3 (APP_Respond) with [magic] and package id [packageId] from the left or right arm. */
    fun respond(
        left: Boolean,
        magic: Long = 0x2C,
        packageId: Long = 1,
    ) {
        val payload = Wire.intField(1, 3) + Wire.intField(2, magic) + Wire.lenField(6, Wire.intField(1, packageId))
        feed(DASH, payload, if (left) "L" else "R")
    }

    /** An Even AI CTRL status from the glasses: 1 WAKE_UP, 3 EXIT. */
    fun ai(status: Long) =
        feed(AI, Wire.intField(1, 1) + Wire.intField(2, 7) + Wire.lenField(3, Wire.intField(1, status)))

    companion object {
        const val DASH = 0x01
        const val LIST = 0x0C
        const val HUB = 0xE0
        const val AI = 0x07
        const val HEARTBEAT = 12
        const val RECEIVE = 2
        const val WAKE_UP = 1L
        const val EXIT = 3L
        const val STEP_MS = 50L
        private const val WRITER = "bleWriteExecutor"
        private const val LENGTH = 3
        private const val SERIAL = 5
        private const val SERVICE = 6
        private const val PAYLOAD = 8
        private const val CRC = 2
        private const val BYTE = 0xFF
    }
}

/** Byte helpers of the widget tests: a top-level field reader and the acks the fake glasses send. */
internal object WidgetWire {
    /** Top-level varint fields of [payload] by number (length-delimited fields skipped). */
    fun fields(payload: ByteArray): Map<Int, Long> {
        val out = mutableMapOf<Int, Long>()
        var at = 0
        while (at < payload.size) {
            val (tag, afterTag) = varint(payload, at)
            val (value, next) = varint(payload, afterTag)
            when ((tag and WIRE_MASK).toInt()) {
                WIRE_VARINT -> {
                    out.putIfAbsent((tag shr FIELD_SHIFT).toInt(), value)
                    at = next
                }

                WIRE_LENGTH -> {
                    at = next + value.toInt()
                }

                else -> {
                    return out
                }
            }
        }
        return out
    }

    private const val WIRE_MASK = 7L
    private const val WIRE_VARINT = 0
    private const val WIRE_LENGTH = 2
    private const val FIELD_SHIFT = 3

    private fun varint(
        bytes: ByteArray,
        from: Int,
    ): Pair<Long, Int> {
        var result = 0L
        var shift = 0
        var at = from
        while (at < bytes.size) {
            val b = bytes[at++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) break
            shift += 7
        }
        return result to at
    }

    /** The ack of the fake glasses: command 2 echoed with the magic; `0x01` code in field 3.2, `0x0C` in 4.4. */
    fun ack(
        service: Int,
        magic: Long,
        code: Long,
    ): ByteArray {
        val (outer, inner) = if (service == WidgetPeer.DASH) 3 to 2 else 4 to 4
        return Wire.intField(1, 2) + Wire.intField(2, magic) + Wire.lenField(outer, Wire.intField(inner, code))
    }
}
