// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.bluetooth.le.ScanCallback
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.gate.FrameGuard
import app.hudcompanion.glasses.text.log.GlassesLog
import app.hudcompanion.glasses.text.log.LogMask
import app.hudcompanion.glasses.text.log.MaskingLog
import app.hudcompanion.glasses.text.pin.ArmPair
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** SAT-PL-G7 (c), SAT-PL-G6 (app-logger half) and the G7 driver run with a pinned pair. */
class PinnedLogDriverRunTest {
    private val decisionShape = Regex("^(ALLOW|DENY) svc=0x[0-9A-F]{2} cmd=-?[0-9]+ bytes=[0-9]+$")

    /** T1.451: a hub frame held while the screen is the firmware's is a DENY line with ` reason=released`. */
    private val releasedShape = Regex("^DENY svc=0x[0-9A-F]{2} cmd=-?[0-9]+ bytes=[0-9]+ reason=released$")
    private val serial = "S" + (100_000_000 + System.nanoTime() % 900_000_000)
    private val address = List(6) { (0xC0 + it).toString(16).uppercase() }.joinToString(":")
    private val name = "Glasses G2_L_" + serial
    private val mfgHex = serial.toByteArray().joinToString(" ") { it.toInt().toString(16).padStart(2, '0') }
    private val text = "Shown" + System.nanoTime()
    private val x3Address = List(6) { (0x5A + it).toString(16).uppercase() }.joinToString(":")
    private val secrets = listOf(serial, address, name, mfgHex, text, x3Address)

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    /**
     * Driver lines in the formats `G2.kt` writes, filled with the planted values. The `connectByAddress failed` line is
     * the driver's exception line (its message holds the address) built by hand in that format: no exception is thrown
     * through the driver here.
     */
    private fun driverLines() =
        listOf(
            "G2: Discovered: $name (SN: $serial) mfgData[16]: $mfgHex",
            "G2: Set device_name to $serial",
            "G2: Connecting to LEFT: $name",
            "G2: connectByAddress - left: $name, right: $address",
            "G2: connectByAddress failed: no device $address",
            "G2: Connected to LEFT: $name",
            "G2: discoverServices SecurityException on LEFT: need permission for $address",
            "G2: Sent RING_CONNECT_INFO for MAC $address",
        )

    @Test
    fun `the mask removes text, address, serial, name and manufacturer hex from every driver line`() {
        val masked = driverLines().map { LogMask.mask(it) }
        for (line in masked) assertTrue(secrets.none { it in line }, line)
        val firstOctet = Regex("""(?<![0-9A-Za-z])${address.substringBefore(':')}(?![0-9A-Za-z])""")
        for (line in masked) assertTrue(!firstOctet.containsMatchIn(line), line)
        assertEquals("G2: Sent RING_CONNECT_INFO for MAC <address>", masked.last(), "an address colon is not the cut")
        assertEquals("ALLOW svc=0xE0 cmd=5 bytes=34", LogMask.mask("ALLOW svc=0xE0 cmd=5 bytes=34"))
        assertEquals(G2GlassesText.READY, LogMask.mask(G2GlassesText.READY))
    }

    @Test
    fun `a log port that throws loses the line, the caller goes on`() {
        MaskingLog(GlassesLog { error("closed") }).line("G2: anything")
    }

    @Test
    fun `G7 pinned pair - an X3 advert opens nothing, the pair gets MIN frames, the log port gets masked lines only`() {
        val pin = ArmPair(address, address.dropLast(1) + "1")
        val asked = CopyOnWriteArrayList<Int>()
        lateinit var rig: DriverRig
        val glasses =
            G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links(MemoryPins(pin))) {
                RigDriver(DriverRig().also { rig = it })
            }
        val gate = DriverHooks.gate
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload -> gate.allow(service, payload).also { asked += service } }
        glasses.connect()
        driverLines().forEach { checkNotNull(DriverHooks.listener).log(it) }
        glasses.showText(text)
        rig.settle()
        val written = rig.packets().size
        val scan = rig.scanFor(DriverRig.SEARCH_ID)
        assertEquals(false, scan.opens(x3Address), "the X3 advert opened a client")
        val shim = TestHooks.logLines.filter { it.startsWith("G2: connect ") }
        assertEquals(listOf(FakeTextDriver.PIN_REFUSAL), shim, "the X3 advert did not reach the shim's address check")
        assertEquals(written, rig.packets().size)
        assertEquals(true, scan.opens(pin.left), "control: the pinned arm's advert did not reach connectGatt")
        val rows = FrameGuard.ALLOWED.flatMap { (service, commands) -> commands.map { service to it } }
        assertTrue(rig.frames().isNotEmpty() && rig.frames().all { it in rows }, "${rig.frames()}")
        val lines = TestHooks.logLines.toList()
        for (line in lines) assertTrue(secrets.none { it in line }, line)
        val decisions = lines.filter { it.startsWith("ALLOW ") || it.startsWith("DENY ") }
        assertEquals(asked.size, decisions.size, "one decision line per frame built")
        assertTrue(decisions.all { decisionShape.matches(it) || releasedShape.matches(it) }, "$decisions")
        glasses.release()
    }

    /**
     * The driver's scan callback, scanning for the left arm (its client dropped), fed adverts that copy the pinned
     * glasses' name and the serial with the search id: only the advertiser's address differs.
     */
    private fun DriverRig.scanFor(searchId: String): ScanAdverts {
        postInline()
        setField("leftGatt", null)
        return ScanAdverts(scanCallback(), name, (searchId + serial).padEnd(SERIAL_LENGTH, '0').take(SERIAL_LENGTH))
    }

    private class ScanAdverts(
        val callback: ScanCallback,
        val name: String,
        val serial: String,
    ) {
        /** True when an advert from [address] reached a connectGatt overload. */
        fun opens(address: String): Boolean {
            DriverHooks.connectApiUsed = null
            callback.onScanResult(ALL_MATCHES, Adverts.result(Adverts.device(name, address), serial))
            return DriverHooks.connectApiUsed != null
        }
    }

    @Test
    fun `the adapter logs through the port only`() {
        val main = moduleMain()
        val loggers = Regex("""android\.util\.Log\b|\bLog\.[deiwv]\(|\bprintln\(|System\.(out|err)""")
        val offenders = main.walk().filter { it.isFile && loggers.containsMatchIn(it.readText()) }.toList()
        assertEquals(emptyList<File>(), offenders)
    }

    private fun moduleMain(): File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .map { File(it, "src/main/kotlin") }
            .first { File(it, "app/hudcompanion/glasses").isDirectory }

    private companion object {
        const val SERIAL_LENGTH = 14
        const val ALL_MATCHES = 1 // ScanSettings.CALLBACK_TYPE_ALL_MATCHES
    }
}
