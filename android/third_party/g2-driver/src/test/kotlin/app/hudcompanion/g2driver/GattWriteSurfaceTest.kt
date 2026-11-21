// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The write surface of the whole module, judged on raw lines (no comment or string stripping, so a call cannot hide
 * behind a `"//"` on its line): a GATT write or connect API appears in the four statements of `G2.kt` and the two
 * `connectGatt` calls of `GattConnect.kt` and nowhere else, and nothing else rides on those lines.
 */
class GattWriteSurfaceTest {
    private val moduleDir: File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "UPSTREAM.md").isFile }
    private val mainDir = File(moduleDir, "src/main/kotlin")
    private val api =
        Regex("""\b(?:writeCharacteristic|writeDescriptor|connectGatt|executeReliableWrite|createRfcomm\w*)\s*\(""")
    private val otherTransports = Regex("""BluetoothSocket|BluetoothServerSocket|BluetoothGattServer|createL2cap""")
    private val rejected =
        """if (!targetGatt.writeCharacteristic(targetChar)) throw java.io.IOException("ble_write_rejected")"""
    private val g2Statements =
        listOf("ok = gatt.writeCharacteristic(char)", rejected, rejected, "gatt.writeDescriptor(descriptor)").sorted()
    private val connectStatements =
        listOf(
            "return device.connectGatt(settings, Runnable::run, callback)",
            "return device.connectGatt(context, auto, callback, BluetoothDevice.TRANSPORT_LE)",
        )

    private fun sources(): Map<String, String> =
        mainDir
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .associate { it.relativeTo(mainDir).path to it.readText() }

    private fun codeLines(text: String): List<String> =
        text.lines().map { it.trim() }.filterNot { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") }

    /** The trimmed lines of [text] that name a GATT API. */
    private fun apiLines(text: String): List<String> = codeLines(text).filter { api.containsMatchIn(it) }

    private fun g2Findings(text: String): List<String> =
        apiLines(text).sorted().let { if (it == g2Statements) emptyList() else it }

    private fun connectFindings(text: String): List<String> =
        apiLines(text).let { if (it == connectStatements) emptyList() else it }

    @Test
    fun `G2 kt holds exactly the four known write statements, with nothing else on their lines`() {
        val g2 = sources().getValue("app/hudcompanion/g2driver/sgcs/G2.kt")
        assertEquals(emptyList<String>(), g2Findings(g2))
    }

    @Test
    fun `GattConnect holds exactly the two connectGatt calls and no other file names a GATT API or transport`() {
        val all = sources()
        assertTrue(all.size >= 10, "found only ${all.keys}")
        assertEquals(emptyList<String>(), connectFindings(all.getValue("app/hudcompanion/g2driver/GattConnect.kt")))
        val others = all.filterKeys { !it.endsWith("sgcs/G2.kt") && !it.endsWith("g2driver/GattConnect.kt") }
        for ((name, text) in others) assertEquals(emptyList<String>(), apiLines(text), name)
        for ((name, text) in all) {
            assertEquals(emptyList<String>(), codeLines(text).filter { otherTransports.containsMatchIn(it) }, name)
        }
    }

    @Test
    fun `a write that rides on a line of G2 kt, hides behind a string slash pair or sits in a shim file is found`() {
        val g2 = sources().getValue("app/hudcompanion/g2driver/sgcs/G2.kt")
        val ride = "        sendToGlasses(packets); val h = \"//\"; r?.writeCharacteristic(c)\n"
        val riding = g2.replace("        sendToGlasses(packets)\n", ride)
        assertFalse(riding == g2)
        assertTrue(g2Findings(riding).isNotEmpty())
        assertTrue(g2Findings(g2 + "\nprivate fun w(g: G, c: C) = g.writeCharacteristic(c)\n").isNotEmpty())
        val other = g2.replace("gatt.writeDescriptor(descriptor)", "gatt.writeDescriptor(other)")
        assertTrue(g2Findings(other).isNotEmpty())
        assertTrue(apiLines("fun rawWrite(g: BluetoothGatt, c: C) = g.writeCharacteristic(c)").isNotEmpty())
        assertTrue(apiLines("fun spaced(g: BluetoothGatt, c: C) = g.writeCharacteristic (c)").isNotEmpty())
        assertTrue(apiLines("val s = \"//\"; g.writeDescriptor(d)").isNotEmpty())
        assertEquals(emptyList<String>(), apiLines("// g.writeCharacteristic(c) is only named in this comment"))
    }
}
