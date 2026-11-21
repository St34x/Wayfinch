// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Acceptance 6 of T1.246: what the app holds as secrets or message text never reaches the log bundle. */
class LogBundleTest {
    // joined, so that the secret scanners of the export do not read it as a literal key
    private val token = listOf("tok", "9f8e7d6c", "5b4a3928", "1706").joinToString("_")
    private val code = "482913"
    private val pem = "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBgkqhkiG9w0BAQEFAASC\n-----END PRIVATE KEY-----"
    private val message = "Meet me at noon, the password is hunter2"
    private val plants = listOf(token, code, "BEGIN PRIVATE KEY", "MIIEvQIBADANBgkq", message, "hunter2")
    private val packages =
        "(app\\.hudcompanion|android|androidx|com\\.android|java|javax|kotlin|kotlinx|dalvik|libcore|okhttp3|okio|sun)"
    private val frame =
        "(\\?|lock held-by=[0-9]{1,6}|native [A-Za-z0-9_.+-]{1,64}\\.so|" +
            "$packages(\\.[A-Za-z0-9_$]+)+\\.[A-Za-z0-9_$<>-]+" +
            "\\(([A-Za-z0-9_$-]+\\.(java|kt)|Unknown Source):[0-9]+\\))"

    private val allowedLine =
        listOf(
            Regex("bundle=1"),
            Regex("created=[0-9]{1,15}"),
            Regex("app\\.version\\.name=([0-9]+\\.[0-9]+\\.[0-9]+(-[0-9a-f]{8,40})?|\\?)"),
            Regex("app\\.version\\.code=[0-9]{1,10}"),
            Regex("device\\.model=([A-Za-z0-9][A-Za-z0-9 ._-]{0,39}|\\?)"),
            Regex("device\\.sdk=[0-9]{1,3}"),
            Regex("device\\.strongbox=(yes|no)"),
            Regex("exit\\.[0-9]{1,2}=[0-9]{1,15} -?[0-9]{1,4} -?[0-9]{1,4}"),
            Regex("exit\\.[0-9]{1,2}\\.desc=([A-Za-z0-9 .,:;()_/#=+-]{1,160}|\\?)"),
            Regex("exit\\.[0-9]{1,2}\\.frame\\.[0-9]{1,2}=$frame"),
            Regex("event\\.[0-9]{1,4}=[0-9]{1,15} (ABOUT_OPEN|LINK_[A-Z]{2,4}|SERVICE_[A-Z]{4,5}) -?[0-9]{1,9}"),
        )

    private fun bundle(
        app: BundleApp,
        device: BundleDevice,
        exits: List<ExitRecord> = emptyList(),
        events: List<LogEvent> = emptyList(),
    ) = buildBundle(BundleFacts(app, device, exits, events), 42)

    private fun hostileRing(dir: File): LogRing {
        val file = File(dir, RING_FILE)
        file.writeText(
            listOf(
                "1000 LINK_UP 1",
                "token=$token",
                code,
                pem,
                "1001 MESSAGE $message",
                "1002 LINK_DOWN 2 $token",
                "1003 SERVICE_START ${code}x",
                "$token 1004 LINK_UP 3",
                "1005 SERVICE_STOP 0",
            ).joinToString("\n", postfix = "\n"),
        )
        return LogRing(file)
    }

    @Test
    fun `no planted token, code, key or message is in the bundle`(
        @TempDir dir: File,
    ) {
        val app = BundleApp("0.0.7-abcdef12\ntoken=$token", 7)
        val device = BundleDevice("Pixel 9 $token\n$pem", 37, true)
        val bundle = bundle(app, device, listOf(ExitRecord(1, 10, 100)), hostileRing(dir).events())
        val bytes = String(bundle.toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)
        plants.forEach { assertFalse(it in bytes, "the bundle holds '$it'") }
    }

    @Test
    fun `every line of the bundle is an allowlisted field`(
        @TempDir dir: File,
    ) {
        val exits = List(20) { ExitRecord(1000L + it, 10, 100, "to https://$token", anrExpected + "x" + "native .so") }
        val events = hostileRing(dir).events()
        val bundle = bundle(BundleApp("0.0.7-abcdef12", 7), BundleDevice("Pixel 9", 37, false), exits, events)
        val bad = bundle.lines().filter { it.isNotEmpty() && allowedLine.none { rule -> rule.matches(it) } }
        assertEquals(emptyList<String>(), bad)
        assertEquals(16, bundle.lines().count { Regex("exit\\.[0-9]+=.*").matches(it) }, "at most 16 exit records")
        assertEquals(16, bundle.lines().count { ".desc=" in it }, "one description per exit record")
        val traced = bundle.lines().filter { ".frame." in it }.map { it.substringBefore(".frame") }
        assertEquals(setOf("exit.0", "exit.1"), traced.toSet(), "frames of the 2 newest traced exits only")
    }

    @Test
    fun `lines of the ring with a known kind and the exact shape survive, all others are dropped`(
        @TempDir dir: File,
    ) {
        val kept = hostileRing(dir).events().map { it.line() }
        assertEquals(listOf("1000 LINK_UP 1", "1005 SERVICE_STOP 0"), kept)
    }

    @Test
    fun `a version name or model out of its shape becomes a question mark`() {
        val bundle = bundle(BundleApp("1.0 beta", 1), BundleDevice("", 37, false))
        assertTrue("app.version.name=?" in bundle.lines())
        assertTrue("device.model=?" in bundle.lines())
    }

    @Test
    fun `the device facts are written as plain fields`() {
        val bundle = bundle(BundleApp("0.0.7-abcdef12", 7), BundleDevice("Pixel 9", 37, true))
        assertEquals(
            listOf(
                "bundle=1",
                "created=42",
                "app.version.name=0.0.7-abcdef12",
                "app.version.code=7",
                "device.model=Pixel 9",
                "device.sdk=37",
                "device.strongbox=yes",
            ),
            bundle.lines().filter { it.isNotEmpty() },
        )
    }

    private val pixel = BundleApp("0.0.7-abcdef12", 7) to BundleDevice("Pixel 9", 37, false)

    @Test
    fun `an ANR exit carries its safe description and the reduced trace in order`() {
        val frames = AnrTrace.reduce(anrDump().asSequence())
        val desc = "user request after error: Input dispatching timed out"
        val lines = bundle(pixel.first, pixel.second, listOf(ExitRecord(5, 6, 100, desc, frames))).lines()
        val expected =
            listOf("exit.0=5 6 100", "exit.0.desc=$desc") + anrExpected.mapIndexed { j, f -> "exit.0.frame.$j=$f" }
        assertEquals(expected, lines.filter { it.startsWith("exit.") })
    }

    @Test
    fun `no canary of the trace or the description reaches the bundle`() {
        val desc = "to $canaryHost token=$canaryToken id=$canaryDevice fp=$CANARY_PRINT code=$CANARY_CODE"
        val exits = listOf(ExitRecord(5, 6, 100, "$desc $CANARY_QUESTION", AnrTrace.reduce(anrDump().asSequence())))
        val bundle = bundle(pixel.first, pixel.second, exits)
        canaries.forEach { assertFalse(it in bundle, "the bundle holds '$it'") }
        assertTrue("exit.0.desc=?" in bundle.lines())
    }

    @Test
    fun `descriptions and frames of the largest input add at most 8 KiB`() {
        val wide = List(100) { "  at app.hudcompanion." + "a".repeat(200) + ".f$it(F.kt:$it)" }
        val dump =
            listOf("\"main\" prio=5 tid=1 Blocked", "  - waiting to lock <0x1> (a a) held by thread 7") + wide + "" +
                "\"w\" prio=5 tid=7 Runnable" + wide + ""
        val frames = AnrTrace.framesOf { CountingStream(dump.joinToString("\n", postfix = "\n"), 5 * 1024 * 1024) }
        assertEquals(48 + 1 + 24, frames.size)
        val exits = List(16) { ExitRecord(it.toLong(), 6, 100, "A".repeat(160), frames) }
        val added = bundle(pixel.first, pixel.second, exits).lines().filter { ".desc=" in it || ".frame." in it }
        assertTrue(added.sumOf { it.length + 1 } <= 8 * 1024, "grew by ${added.sumOf { it.length + 1 }} bytes")
        assertEquals(16, added.count { ".desc=A" in it })
        assertTrue(added.count { ".frame." in it } > 0)
    }
}
