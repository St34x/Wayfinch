// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Random

// QA of T1.420, acceptance id AC-3 (bounds, hostile streams) and the empty/null description. Fixtures: AnrExportQaRig.
internal class AnrExportQaBoundsTest : AnrExportQaRig() {
    // ---- AC-3: bounds, 2 newest, hostile streams ----

    @Test
    fun `ac3 a 5 MiB stream is read at most 256 KiB, closed, and gives at most 48 + 1 + 24 frames`() {
        val head =
            (
                "\"main\" prio=5 tid=1 Blocked\n  - waiting to lock <0x1> (a b) held by thread 7\n" +
                    (0 until 100).joinToString("") { "  at app.hudcompanion.Deep.f$it(Deep.kt:$it)\n" } +
                    "\n\"w\" prio=5 tid=7 Sleeping\n" +
                    (0 until 100).joinToString("") { "  at java.lang.Thread.g$it(Thread.java:$it)\n" } + "\n"
            ).toByteArray()
        val data = head + ByteArray(5 * 1024 * 1024 - head.size) { 'x'.code.toByte() }
        val stream = QaStream(data)
        val frames = AnrTrace.framesOf { stream }
        assertTrue(stream.served <= 256 * 1024, "read ${stream.served}")
        assertTrue(stream.closed)
        assertEquals(48 + 1 + 24, frames.size)
        assertEquals("app.hudcompanion.Deep.f47(Deep.kt:47)", frames[47])
        assertEquals("lock held-by=7", frames[48])
        assertEquals("java.lang.Thread.g23(Thread.java:23)", frames.last())
    }

    @Test
    fun `ac3 the bundle grows by at most 8 KiB with 16 exits of 160-char descriptions and two worst-case traces`() {
        val longClass = "app.hudcompanion." + "a".repeat(180) + ".C"
        val frameLine = "  at $longClass.m(F.kt:1)"
        val lines =
            listOf("\"main\" prio=5 tid=1 Blocked") + List(48) { frameLine } + "" + "\"h\" prio=5 tid=2 Blocked" +
                List(24) { frameLine }
        val frames = AnrTrace.reduce(lines.asSequence())
        val desc = "a".repeat(160)
        val exits = List(20) { ExitRecord(1_700_000_000_000L + it, 6, 100, desc, frames) }
        val base = List(16) { "exit.$it=${exits[it].timeMillis} 6 100\n" }.sumOf { it.length }
        val grown = qaBundle(exits).length - (qaBundle(emptyList()).length + base)
        println("QA-420 growth fact: $grown bytes, frames=${frames.size}")
        assertTrue(grown <= 8 * 1024, "grew by $grown")
        assertEquals(16, qaBundle(exits).lines().count { it.matches(Regex("""exit\.\d+=.*""")) })
    }

    @Test
    fun `ac3 only the two newest exits with frames get frame lines`() {
        val frames = listOf("android.os.Looper.loop(Looper.java:319)", "lock held-by=5")
        val none = ExitRecord(9L, 6, 100, "x", emptyList())
        val withFrames = ExitRecord(8L, 6, 100, "x", frames)
        val bundle = qaBundle(listOf(withFrames, withFrames, withFrames, withFrames))
        assertEquals(
            setOf(0, 1),
            bundle
                .lines()
                .filter {
                    ".frame." in it
                }.map { it.substringAfter("exit.").substringBefore(".").toInt() }
                .toSet(),
        )
        val skip = qaBundle(listOf(none, withFrames, withFrames, withFrames)).lines().filter { ".frame." in it }
        assertEquals(setOf(1, 2), skip.map { it.substringAfter("exit.").substringBefore(".").toInt() }.toSet())
    }

    @Test
    fun `ac3 null and throwing streams give no frames and the bundle is still built`() {
        assertEquals(emptyList<String>(), AnrTrace.framesOf { null })
        assertEquals(emptyList<String>(), AnrTrace.framesOf { throw IOException("gone") })
        val partial =
            object : InputStream() {
                var n = 0
                var closed = false

                override fun read(): Int = if (n++ < 20) 'a'.code else throw IOException("broken")

                override fun close() {
                    closed = true
                }
            }
        assertEquals(emptyList<String>(), AnrTrace.framesOf { partial })
        assertTrue(partial.closed)
        val bundle = qaBundle(listOf(ExitRecord(1L, 6, 100, "ok", AnrTrace.framesOf { null })))
        assertFalse(bundle.lines().any { ".frame." in it })
        assertTrue("exit.0=1 6 100" in bundle)
    }

    @Test
    fun `ac3 fact - an unchecked exception from the stream is not caught by framesOf`() {
        val result = runCatching { AnrTrace.framesOf { throw IllegalStateException("not an IOException") } }
        println("QA-420 fact: framesOf with an IllegalStateException -> ${result.exceptionOrNull()}")
        assertTrue(result.isFailure)
        val closing =
            object : InputStream() {
                override fun read(): Int = -1

                override fun close() = throw IOException("close failed")
            }
        println("QA-420 fact: close() failure -> ${AnrTrace.framesOf { closing }}")
    }

    @Test
    fun `ac3 binary garbage and invalid UTF-8 give only reduced frames and no exception`() {
        val rnd = Random(420)
        val noise = ByteArray(300 * 1024).also(rnd::nextBytes)
        val planted =
            "\n\"main\" prio=5 tid=1 Blocked\n  at app.hudcompanion.A.b(A.kt:1)\n  \u0000\u0000at x\n"
                .toByteArray()
        val stream = QaStream(noise + planted)
        val frames = AnrTrace.framesOf { stream }
        assertTrue(stream.closed)
        assertTrue(frames.size <= 73)
        frames.forEach { assertTrue(AnrTrace.isReduced(it), it) }
        val atStart = AnrTrace.framesOf { ByteArrayInputStream(planted + noise) }
        assertEquals(listOf("app.hudcompanion.A.b(A.kt:1)"), atStart.take(1))
        atStart.forEach { assertTrue(AnrTrace.isReduced(it), it) }
    }

    @Test
    fun `ac3 malformed dumps - no tid, huge tid, two mains, a main that holds its own lock, 1 MiB without a newline`() {
        assertEquals(
            emptyList<String>(),
            AnrTrace.reduce(sequenceOf("\"main\" prio=5", "  at app.hudcompanion.A.b(A.kt:1)")),
        )
        assertEquals(
            emptyList<String>(),
            AnrTrace.reduce(sequenceOf("\"main\" prio=5 tid=12345678 Blocked", "  at app.hudcompanion.A.b(A.kt:1)")),
        )
        val twoMains =
            sequenceOf(
                "\"main\" prio=5 tid=1 Blocked",
                "  at app.hudcompanion.First.a(First.kt:1)",
                "",
                "\"main\" prio=5 tid=2 Blocked",
                "  at app.hudcompanion.Second.a(Second.kt:1)",
                "",
            )
        assertEquals(listOf("app.hudcompanion.First.a(First.kt:1)"), AnrTrace.reduce(twoMains))
        val self =
            sequenceOf(
                "\"main\" prio=5 tid=1 Blocked",
                "  - waiting to lock <0x1> (a b) held by thread 1",
                "  at app.hudcompanion.A.b(A.kt:1)",
                "",
            )
        assertEquals(listOf("app.hudcompanion.A.b(A.kt:1)", "lock held-by=1"), AnrTrace.reduce(self))
        val oneLine = "x".repeat(1024 * 1024).toByteArray()
        val s = QaStream(oneLine)
        assertEquals(emptyList<String>(), AnrTrace.framesOf { s })
        assertTrue(s.served <= 256 * 1024 && s.closed)
        val longFrame = "  at app.hudcompanion." + "a".repeat(300) + ".C.m(C.kt:1)"
        assertEquals(listOf("?"), AnrTrace.reduce(sequenceOf("\"main\" prio=5 tid=1 Blocked", longFrame)))
    }

    @Test
    fun `ac3 a header-like line of quotes and spaces is reduced in bounded time`() {
        for (kib in listOf(8, 16, 32)) {
            val line = "\" ".repeat(kib * 512)
            val start = System.nanoTime()
            val out = AnrTrace.reduce(sequenceOf(line, "  at app.hudcompanion.A.b(A.kt:1)"))
            val ms = (System.nanoTime() - start) / 1_000_000
            println("QA-420 fact: $kib KiB quote/space line reduced in $ms ms -> $out")
            assertTrue(ms < 20_000, "took $ms ms for $kib KiB")
        }
    }

    @Test
    fun `fact - names inside an allowed package are not runtime data and are kept as they are`() {
        val lines =
            listOf(
                "\"main\" prio=5 tid=1 Blocked",
                "  at app.hudcompanion.X.run($qaToken.kt:1)",
                "  at app.hudcompanion.X.$qaToken(X.kt:1)",
                "  at app.hudcompanion.$qaToken.run(Run.kt:1)",
            )
        AnrTrace.reduce(lines.asSequence()).forEach { println("QA-420 fact: allowed-package frame -> $it") }
    }

    // ---- empty / null description ----

    @Test
    fun `a null, empty or blank description is a question mark and an ExitRecord without detail still builds`() {
        assertEquals("exit.0.desc=?", qaDesc(null))
        assertEquals("exit.0.desc=?", qaDesc(""))
        println("QA-420 desc fact: a single space -> '${qaDesc(" ")}'")
        val bundle = qaBundle(listOf(ExitRecord(5L, 10, 100)))
        assertTrue("exit.0=5 10 100\nexit.0.desc=?\n" in bundle, bundle)
    }

    @Test
    fun `descriptions of exactly 160 and 161 characters, newline, NUL and non-ASCII`() {
        assertEquals("exit.0.desc=" + "a".repeat(160), qaDesc("a".repeat(160)))
        assertEquals("exit.0.desc=?", qaDesc("a".repeat(161)))
        assertEquals("exit.0.desc=?", qaDesc("a\nb"))
        assertEquals("exit.0.desc=?", qaDesc("a\u0000b"))
        assertEquals("exit.0.desc=?", qaDesc("caf\u00e9"))
        assertEquals("exit.0.desc=?", qaDesc("12345678"))
        assertEquals("exit.0.desc=1234567", qaDesc("1234567"))
        assertEquals("exit.0.desc=?", qaDesc("a.b"))
        assertEquals("exit.0.desc=?", qaDesc("java.lang.Foo then evil.Name"))
    }
}
