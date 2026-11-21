// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.service.LinkChange
import app.hudcompanion.service.RingEvents
import app.hudcompanion.service.RingKind
import app.hudcompanion.service.ServiceLog
import app.hudcompanion.service.StartCode
import app.hudcompanion.service.StopCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * T1.377b R4-5 and SEC-SPEC-21 (JVM half): the debug build's writer puts the four service and link kinds into the
 * ring as the lines [LogEvent] defines, every one of them survives the export, and nothing but kind, time and number
 * can be in a line (canary host, device id, token, fingerprint and enrolment code never appear).
 */
class RingEventsTest {
    private val canaries =
        listOf(
            "canary-host.example.test",
            "dev-9f3a77c2-canary-device-id",
            listOf("tok", "canary", "5b4a3928").joinToString("_"),
            "AB:CD:EF:01:23:45:67:89:canary:fingerprint",
            "482913",
        )

    private fun ringIn(dir: File) = File(dir, RING_FILE)

    private fun logOver(file: File): ServiceLog = ServiceLog(RingEvents.sinkFor(file), { 1_700_000_000_000L })

    private fun driveEverything(log: ServiceLog) {
        StartCode.entries.forEach { log.serviceStart(it) }
        LinkState.entries.forEach { log.link(LinkChange(up = true, state = it)) }
        LinkState.entries.forEach { log.link(LinkChange(up = false, state = it)) }
        StopCode.entries.forEach { log.serviceStop(it) }
    }

    @Test
    fun `each of the four kinds is written as the line LogEvent defines`(
        @TempDir dir: File,
    ) {
        val log = logOver(ringIn(dir))
        log.serviceStart(StartCode.ENROL)
        log.link(LinkChange(up = true, state = LinkState.NO_CONNECTION))
        log.link(LinkChange(up = false, state = LinkState.ACCESS_DENIED))
        log.serviceStop(StopCode.STOP)
        assertEquals(
            listOf(
                "1700000000000 SERVICE_START 1",
                "1700000000000 LINK_UP 0",
                "1700000000000 LINK_DOWN 1",
                "1700000000000 SERVICE_STOP 2",
            ),
            LogRing(ringIn(dir)).events().map { it.line() },
        )
    }

    @Test
    fun `every kind the main source can write is a kind of the ring`() {
        val ring = LogEvent.Kind.entries.map { it.name }
        val written = RingKind.entries.map { it.name }
        assertEquals(emptyList<String>(), written.filterNot { it in ring })
    }

    @Test
    fun `a ring that cannot be written never throws into the service`(
        @TempDir dir: File,
    ) {
        val blocked = ringIn(dir).apply { mkdir() }
        File(blocked, "keep").writeText("x")
        driveEverything(logOver(blocked))
        assertTrue(blocked.isDirectory)
    }

    @Test
    fun `two writers of the same file lose no line`(
        @TempDir dir: File,
    ) {
        val file = ringIn(dir)
        val start = CountDownLatch(1)
        val workers =
            List(2) { w ->
                thread {
                    start.await()
                    val log = ServiceLog(RingEvents.sinkFor(file), { 5L })
                    repeat(PER_WRITER) { log.link(LinkChange(up = w == 0, state = LinkState.NO_CONNECTION)) }
                }
            }
        start.countDown()
        workers.forEach { it.join() }
        val events = LogRing(file).events()
        assertEquals(2 * PER_WRITER, events.size)
        assertEquals(PER_WRITER, events.count { it.kind == LogEvent.Kind.LINK_UP })
    }

    @Test
    fun `the exported bundle holds the four kinds and none of the canaries`(
        @TempDir dir: File,
    ) {
        val log = logOver(ringIn(dir))
        driveEverything(log)
        val events = LogRing(ringIn(dir)).events()
        val facts = BundleFacts(BundleApp("0.0.7-abcdef12", 7), BundleDevice("Pixel 9", 37, true), emptyList(), events)
        val bundle = buildBundle(facts, 42)
        assertEquals(setOf("SERVICE_START", "SERVICE_STOP", "LINK_UP", "LINK_DOWN"), kindsOf(bundle))
        canaries.forEach { assertFalse(it in bundle, "the bundle holds '$it'") }
        assertTrue(bundle.lines().filter { it.startsWith("event.") }.all { EVENT.matches(it) })
    }

    @Test
    fun `the closed-set check flags a line that names a host`() {
        val planted = "event.0=1000 LINK_UP 0 host=${canaries[0]}"
        assertFalse(EVENT.matches(planted))
        assertTrue(canaries[0] in planted)
    }

    private fun kindsOf(bundle: String): Set<String> {
        val lines = bundle.lines().filter { it.startsWith("event.") }
        return lines.map { it.substringAfter('=').split(' ')[1] }.toSet()
    }

    private companion object {
        const val PER_WRITER = 25
        val EVENT = Regex("""event\.[0-9]{1,4}=[0-9]{1,15} (SERVICE_START|SERVICE_STOP|LINK_UP|LINK_DOWN) [0-9]{1,2}""")
    }
}
