// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * QA acceptance of T1.366 (frame gate: the mic row `0xE0:15`), written from the task text and the threat model
 * (MO-1, SAT-DT-366-01/02) and not from the developer's tests: its own oracle is a hex regex over the whole payload,
 * it does not read `MicRow`, and it enumerates the denied space (every state byte, every truncation, trailing byte,
 * wrong varint length, extra field, non-minimal tag, the neighbouring commands) before it fuzzes.
 */
class MicRowQaTest {
    private val guard = FrameGuard()

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun hex(payload: ByteArray): String = payload.joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    private fun hub(payload: ByteArray): Boolean = guard.decide(HUB, payload).allowed

    /** `08 0F 10 <magic varint> 92 01 02 08 <state>`, the whole mic message, magic given as raw bytes. */
    private fun frame(
        magic: ByteArray,
        state: Int,
    ): ByteArray = bytes(0x08, 0x0F, 0x10) + magic + bytes(0x92, 0x01, 0x02, 0x08, state)

    private fun on(): ByteArray = frame(bytes(0x00), 1)

    private fun off(): ByteArray = frame(bytes(0x00), 0)

    /**
     * The oracle, MO-1 in one regex: field 1 = 15, field 2 a varint of 1-10 bytes (the tenth at most 01), field 18 of
     * length 2 holding `08 00` or `08 01`, and nothing after. Only meaningful for payloads that start `08 0F`.
     */
    private fun shouldPass(payload: ByteArray): Boolean {
        val m = oracle.matchEntire(hex(payload)) ?: return false
        val continued = m.groupValues[1].length / 2
        val last = m.groupValues[2].toInt(16)
        return continued < 9 || last <= 1
    }

    @Test
    fun `exactly the mic on and mic off frames pass, with the log line of an allowed row`() {
        assertEquals("ALLOW svc=0xE0 cmd=15 bytes=9", guard.decide(HUB, on()).line)
        assertEquals("ALLOW svc=0xE0 cmd=15 bytes=9", guard.decide(HUB, off()).line)
        assertTrue(on().contentEquals(bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01)))
        assertTrue(off().contentEquals(bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x00)))
        for (length in 1..10) {
            val magic = ByteArray(length) { if (it < length - 1) 0x80.toByte() else 0x01 }
            for (state in 0..1) assertTrue(hub(frame(magic, state)), "magic of $length bytes, state $state")
        }
    }

    @Test
    fun `every state byte except 0 and 1 is denied`() {
        for (state in 2..255) {
            val decision = guard.decide(HUB, frame(bytes(0x00), state))
            assertFalse(decision.allowed, "state=$state")
            assertEquals("DENY svc=0xE0 cmd=15 bytes=9", decision.line)
        }
    }

    @Test
    fun `every truncation and every trailing byte of both frames and of a ten-byte magic is denied`() {
        val ten = ByteArray(10) { if (it < 9) 0xFF.toByte() else 0x01 }
        for (full in listOf(on(), off(), frame(ten, 1), frame(ten, 0))) {
            for (size in 0 until full.size) assertFalse(hub(full.copyOf(size)), "truncated to $size of ${hex(full)}")
            for (extra in 0..255) assertFalse(hub(full + bytes(extra)), "trailing $extra on ${hex(full)}")
            assertFalse(hub(full + full), "frame twice")
            assertFalse(hub(full + bytes(0x00, 0x00)), "two trailing bytes")
        }
    }

    @Test
    fun `wrong varint lengths of field 2 are denied`() {
        val tail = bytes(0x92, 0x01, 0x02, 0x08, 0x01)
        val head = bytes(0x08, 0x0F, 0x10)
        assertFalse(hub(head + tail), "field 2 without a value")
        assertFalse(hub(head + bytes(0x80) + tail), "a continuation byte swallows the tag")
        assertFalse(hub(head + ByteArray(9) { 0xFF.toByte() } + tail), "nine continuation bytes, no end")
        assertFalse(hub(head + ByteArray(10) { 0xFF.toByte() } + tail), "ten continuation bytes")
        assertFalse(hub(head + ByteArray(11) { 0x80.toByte() } + bytes(0x00) + tail), "twelve bytes")
        for (top in 2..255) {
            val wide = head + ByteArray(9) { 0x80.toByte() } + bytes(top) + tail
            assertFalse(hub(wide), "tenth byte $top does not fit 64 bits")
        }
        assertTrue(hub(head + ByteArray(9) { 0x80.toByte() } + bytes(0x01) + tail), "tenth byte 01 fits")
        assertTrue(hub(head + ByteArray(9) { 0x80.toByte() } + bytes(0x00) + tail), "tenth byte 00 is a varint")
    }

    @Test
    fun `an extra field, a repeated field, a reordered field and a wrong wire type are denied`() {
        val denied =
            mapOf(
                "extra field after 18" to on() + bytes(0x18, 0x00),
                "extra field before 2" to bytes(0x08, 0x0F, 0x18, 0x00, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01),
                "extra field after 2" to bytes(0x08, 0x0F, 0x10, 0x00, 0x18, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01),
                "field 18 length 1" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x01, 0x08),
                "field 18 length 3" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x03, 0x08, 0x01, 0x10),
                "field 18 length 0" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x00),
                "inner field 2 not 1" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x02, 0x10, 0x01),
                "inner wire type 2" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x02, 0x0A, 0x01),
                "field 17 for 18" to bytes(0x08, 0x0F, 0x10, 0x00, 0x8A, 0x01, 0x02, 0x08, 0x01),
                "field 19 for 18" to bytes(0x08, 0x0F, 0x10, 0x00, 0x9A, 0x01, 0x02, 0x08, 0x01),
                "field 2 as length-delimited" to bytes(0x08, 0x0F, 0x12, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01),
                "field 3 for 2" to bytes(0x08, 0x0F, 0x18, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01),
                "field 1 repeated" to bytes(0x08, 0x0F, 0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01),
                "field 18 before field 2" to bytes(0x08, 0x0F, 0x92, 0x01, 0x02, 0x08, 0x01, 0x10, 0x00),
                "field 18 only" to bytes(0x08, 0x0F, 0x92, 0x01, 0x02, 0x08, 0x01),
                "command only" to bytes(0x08, 0x0F),
                "command and field 2" to bytes(0x08, 0x0F, 0x10, 0x00),
                "empty" to ByteArray(0),
            )
        for ((name, payload) in denied) assertFalse(hub(payload), "$name: ${hex(payload)}")
    }

    @Test
    fun `non-minimal tags, lengths, states and commands are denied`() {
        val denied =
            mapOf(
                "field 1 tag 88 00" to bytes(0x88, 0x00, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01),
                "command 8F 00" to bytes(0x08, 0x8F, 0x00, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01),
                "command 8F 80 00" to bytes(0x08, 0x8F, 0x80, 0x00, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01),
                "command 8F 80 80 00" to bytes(0x08, 0x8F, 0x80, 0x80, 0x00, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01),
                "field 2 tag 90 00" to bytes(0x08, 0x0F, 0x90, 0x00, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01),
                "field 18 tag 92 81 00" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x81, 0x00, 0x02, 0x08, 0x01),
                "field 18 tag 92 81 80 00" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x81, 0x80, 0x00, 0x02, 0x08, 0x01),
                "length 82 00" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x82, 0x00, 0x08, 0x01),
                "inner tag 88 00" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x03, 0x88, 0x00, 0x01),
                "state 81 00" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x03, 0x08, 0x81, 0x00),
                "state 80 00" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x03, 0x08, 0x80, 0x00),
                "state 01 80 00" to bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x04, 0x08, 0x81, 0x80, 0x00),
            )
        for ((name, payload) in denied) assertFalse(hub(payload), "$name: ${hex(payload)}")
    }

    @Test
    fun `the neighbouring commands 0 to 300 decide on the command alone except 15 and never pass as 19`() {
        val rows = setOf(0, 3, 5, 7, 9, 12)
        for (command in 0..300) {
            val head = bytes(0x08) + varint(command)
            val body = bytes(0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01)
            val bare = hub(head)
            val shaped = hub(head + body)
            val expectedBare = command in rows
            val expectedShaped = command in rows || command == 15
            assertEquals(expectedBare, bare, "bare command $command")
            assertEquals(expectedShaped, shaped, "mic-shaped command $command")
        }
        assertFalse(hub(bytes(0x08, 0x13, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01)), "0xE0:19 with the mic body")
        assertFalse(hub(bytes(0x08, 0x13)), "0xE0:19 bare")
        assertFalse(hub(bytes(0x08, 0x13, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x00)), "0xE0:19 with the off body")
        assertFalse(hub(bytes(0x08, 0x93, 0x00, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01)), "0xE0:19 non-minimal")
        assertTrue(FrameGuard.ALLOWED[HUB].orEmpty().none { it == 19 })
        assertEquals(setOf(19), FrameGuard.DENIED_COMMANDS[HUB])
    }

    @Test
    fun `the mic frame passes on no service but 0xE0`() {
        for (service in -300..600) {
            if (service == HUB) continue
            for (payload in listOf(on(), off())) {
                assertFalse(guard.decide(service, payload).allowed, "svc=$service")
            }
        }
    }

    @Test
    fun `all one and two byte tails after the head of a valid frame follow the oracle`() {
        val head = bytes(0x08, 0x0F, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08)
        var passed = 0
        for (a in 0..255) {
            val one = head + bytes(a)
            assertEquals(shouldPass(one), hub(one), hex(one))
            if (hub(one)) passed++
            for (b in 0..255) {
                val two = head + bytes(a, b)
                assertFalse(hub(two), hex(two))
            }
        }
        assertEquals(2, passed, "exactly state 0 and state 1")
    }

    @Test
    fun `fuzz of 400000 mutated mic frames agrees with the oracle and every pass is on or off`() {
        val random = Random(0x3660)
        val ten = ByteArray(10) { if (it < 9) 0xFF.toByte() else 0x01 }
        val bases = listOf(on(), off(), frame(ten, 1), frame(ten, 0), frame(bytes(0x80, 0x01), 1))
        var passes = 0
        repeat(FUZZ) {
            val payload = mutate(bases[random.nextInt(bases.size)], random)
            if (payload.size >= 2 && payload[0] == 0x08.toByte() && payload[1] == 0x0F.toByte()) {
                val got = hub(payload)
                assertEquals(shouldPass(payload), got, hex(payload))
                if (got) passes++
            }
        }
        assertTrue(passes > 1_000, "the fuzz must reach the allowed side too: $passes")
    }

    @Test
    fun `the decision is stateless across 8 threads sharing one guard and 8 guards of their own`() {
        val cases =
            listOf(
                Triple(HUB, on(), true),
                Triple(HUB, off(), true),
                Triple(HUB, frame(bytes(0x00), 2), false),
                Triple(HUB, bytes(0x08, 0x0F), false),
                Triple(HUB, bytes(0x08, 0x13, 0x10, 0x00, 0x92, 0x01, 0x02, 0x08, 0x01), false),
                Triple(HUB, bytes(0x08, 0x05), true),
                Triple(0x80, on(), false),
            )
        val shared = FrameGuard()
        val wrong = AtomicInteger()
        val pool = Executors.newFixedThreadPool(THREADS)
        val start = CountDownLatch(1)
        val done = CountDownLatch(THREADS)
        repeat(THREADS) { id ->
            pool.execute {
                val own = FrameGuard()
                val random = Random(id)
                start.await()
                repeat(ROUNDS) {
                    val (service, payload, expected) = cases[random.nextInt(cases.size)]
                    val a = shared.decide(service, payload)
                    val b = own.decide(service, payload)
                    if (a.allowed != expected || b.allowed != expected || a.line != b.line) wrong.incrementAndGet()
                }
                done.countDown()
            }
        }
        start.countDown()
        assertTrue(done.await(120, TimeUnit.SECONDS), "threads did not finish")
        pool.shutdownNow()
        assertEquals(0, wrong.get(), "decisions that depended on order or thread")
    }

    @Test
    fun `no instance state in the guard or in the mic check`() {
        for (name in listOf("FrameGuard", "MicRow")) {
            val cls = Class.forName("app.hudcompanion.glasses.gate.$name")
            val mutable =
                cls.declaredFields.filter {
                    !it.isSynthetic && (!Modifier.isStatic(it.modifiers) || !Modifier.isFinal(it.modifiers))
                }
            // Kotlin's `object` keeps its INSTANCE field static final; any other field must be static final too
            assertEquals(emptyList<String>(), mutable.map { it.name }, "$name holds mutable or per-instance state")
        }
    }

    private fun mutate(
        base: ByteArray,
        random: Random,
    ): ByteArray {
        val out = base.toMutableList()
        repeat(1 + random.nextInt(3)) {
            when (random.nextInt(3)) {
                0 -> if (out.isNotEmpty()) out[random.nextInt(out.size)] = random.nextInt().toByte()
                1 -> out.add(random.nextInt(out.size + 1), pick(random))
                else -> if (out.isNotEmpty()) out.removeAt(random.nextInt(out.size))
            }
        }
        return out.toByteArray()
    }

    private fun pick(random: Random): Byte =
        if (random.nextBoolean()) interesting[random.nextInt(interesting.size)] else random.nextInt().toByte()

    private fun varint(value: Int): ByteArray {
        val out = ArrayList<Byte>()
        var rest = value
        while (rest >= 0x80) {
            out.add(((rest and 0x7F) or 0x80).toByte())
            rest = rest ushr 7
        }
        out.add(rest.toByte())
        return out.toByteArray()
    }

    private companion object {
        const val HUB = 0xE0
        const val FUZZ = 400_000
        const val THREADS = 8
        const val ROUNDS = 25_000
        val oracle = Regex("^080F10((?:[89A-F][0-9A-F]){0,9})([0-7][0-9A-F])92010208(?:0[01])$")
        val interesting =
            byteArrayOf(0x00, 0x01, 0x02, 0x08, 0x0F, 0x10, 0x13, 0x18, 0x7F, 0x80.toByte(), 0x92.toByte(), -1)
    }
}
