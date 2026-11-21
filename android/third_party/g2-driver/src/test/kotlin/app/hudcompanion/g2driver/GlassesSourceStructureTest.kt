// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Structure of the vendored `G2.kt`: every write passes the gate, every connect passes the veto. The write checks
 * follow the bytes: a characteristic value is set in three places only, each from a packet of a `buildPackets` list,
 * and each write helper has the call sites listed here and no other, with the argument named here. The packet-use,
 * shadow and characteristic rules ([PacketUses]) and their planted breaks are in [PacketUseRulesTest].
 */
internal object G2Structure {
    val moduleDir: File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "UPSTREAM.md").isFile }
    val source = File(moduleDir, "src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readText()
    const val GATE_CALL = "app.hudcompanion.g2driver.DriverHooks.frameGate(serviceId, payload)"
    private val member = Regex("""\n {4}(?:(?:private|internal|override|public|suspend|inline) )*(?:fun|val|var) """)
    private val fromBuilder = Regex("""val packets =\s*sendManager\.buildPackets\(""")
    private val packetsAssigned = Regex("""\bpackets\s*=(?!=)""")
    private val backtick = Regex("""`[^`\n]+`""")

    /** The comment-free main sources of the module other than `G2.kt` (for the extension and alias rules). */
    val otherSources: List<String> by lazy {
        File(moduleDir, "src/main/kotlin")
            .walk()
            .filter { it.isFile && it.extension == "kt" && it.name != "G2.kt" }
            .map { code(it.readText()) }
            .toList()
    }

    fun code(text: String): String =
        text.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("//[^\\n]*"), "")

    fun count(
        pattern: String,
        text: String,
    ): Int = Regex(pattern).findAll(code(text)).count()

    /** The class member (function or property, declared at four spaces) around [index] of comment-free [code]. */
    fun memberAt(
        code: String,
        index: Int,
    ): String {
        val starts = member.findAll(code).map { it.range.first }.toList()
        val from = starts.lastOrNull { it <= index } ?: 0
        val to = starts.firstOrNull { it > index } ?: code.length
        return code.substring(from, to)
    }

    private fun memberOf(
        code: String,
        signature: String,
    ): String = code.indexOf(signature).let { if (it < 0) "" else memberAt(code, it) }

    private fun calls(
        name: String,
        code: String,
    ): List<MatchResult> = Regex("""(?<!fun )\b$name\s*\(""").findAll(code).toList()

    /** The index after the paren that closes the one opened just before [open], or -1 when it never closes. */
    private fun closeOf(
        code: String,
        open: Int,
    ): Int {
        var depth = 1
        var at = open
        while (depth > 0 && at < code.length) {
            depth += mapOf('(' to 1, ')' to -1)[code[at]] ?: 0
            at++
        }
        return if (depth == 0) at else -1
    }

    /** True when the `buildPackets(` call opened at [open] is the whole statement: parens close, nothing follows. */
    private fun wholeStatement(
        code: String,
        open: Int,
    ): Boolean {
        val end = closeOf(code, open)
        val rest = code.substring(maxOf(end, 0)).lineSequence()
        val nextLine =
            rest
                .drop(1)
                .firstOrNull { it.isNotBlank() }
                .orEmpty()
                .trimStart()
        return end >= 0 && rest.first().isBlank() && !CONTINUATION.containsMatchIn(nextLine)
    }

    /** True when the `sendToGlasses(sendManager.buildPackets(...))` argument at [open] is that call alone. */
    private fun builderAlone(
        code: String,
        open: Int,
    ): Boolean = closeOf(code, open).let { it > 0 && code.substring(it).trimStart().startsWith(")") }

    /** Write helpers referenced, quoted or reflected, and bytes written into a packet: none of them may exist. */
    private fun indirectWrites(c: String): Map<String, Boolean> =
        mapOf(
            "a write helper is taken as a function reference" to
                (count("""::\s*(?:writeTo|writeOnePacket|sendToGlasses)\b""", c) == 0),
            "a backtick-quoted identifier outside comments" to (count(backtick.pattern, c) == 0),
            "reflection is used" to (count("""getDeclaredMethod|getMethod\s*\(|\.invoke\s*\(""", c) == 0),
            "bytes are written into a packet array" to (count(PACKET_OVERWRITE, c) == 0),
        )

    /** Everything wrong with [text] as `G2.kt` beside the main sources [others], as sentences; empty when fine. */
    fun violations(
        text: String,
        others: List<String> = otherSources,
    ): List<String> {
        val first = "class G2SendManager.*?fun buildPackets\\([^)]*\\)[^{]*\\{\\s*if \\(!"
        val hook = Regex(first + Regex.escape(GATE_CALL) + "\\) return emptyList\\(\\)", RegexOption.DOT_MATCHES_ALL)
        val checks =
            mapOf(
                "writeCharacteristic is not called exactly 3 times" to
                    (count("""\.writeCharacteristic\s*\(""", text) == 3),
                "buildPackets has not exactly 1 caller" to
                    (count("""BLETransport\s*\.\s*buildPackets\s*\(""", text) == 1),
                "the gate is not the first statement of G2SendManager.buildPackets" to hook.containsMatchIn(code(text)),
                "writeDescriptor is not called exactly once" to (count("""\.writeDescriptor\s*\(""", text) == 1),
                "the descriptor block is not the notification switch on the config descriptor" to
                    (count(DESCRIPTOR_BLOCK, text) == 1),
                "connectGatt outside GattConnect" to (count("""\.connectGatt\s*\(""", text) == 0),
                "GattConnect.connect has not exactly 4 call sites" to
                    (count("""GattConnect\.connect\s*\(""", text) == 4),
            ) + indirectWrites(code(text))
        val failed = checks.filterValues { !it }.keys.toList()
        return failed + writePathViolations(code(text)) + packetRuleViolations(code(text), others.map { code(it) })
    }

    /** The data flow of a write: buildPackets -> sendToGlasses -> writeOnePacket -> writeTo -> writeCharacteristic. */
    private fun writePathViolations(c: String): List<String> {
        val checks =
            mapOf(
                "writeTo is not called exactly twice, from writeOnePacket, with its packet" to writeToOk(c),
                "writeOnePacket is not called exactly twice, from sendToGlasses, with an element of its packets" to
                    writeOnePacketOk(c),
                "sendToGlasses has not exactly $SEND_CALLS call sites" to
                    (calls("sendToGlasses", c).size == SEND_CALLS),
                "a sendToGlasses argument is not a sendManager.buildPackets result" to sendArgumentsOk(c),
                "sendManager.buildPackets has not exactly $BUILD_CALLS call sites" to
                    (count("""sendManager\.buildPackets\(""", c) == BUILD_CALLS),
                ".value is not assigned exactly as char/targetChar = packet and descriptor = the switch" to
                    valueAssignmentsOk(c),
                "setValue is called" to (count("""\bsetValue\s*\(""", c) == 0),
                "a writeCharacteristic takes more than the characteristic" to
                    (count("""\.writeCharacteristic\s*\((?:char|targetChar)\)""", c) == 3),
                "a file or notification write does not loop over a buildPackets list" to loopsOk(c),
                "a write helper body is not the pinned text (writeTo, writeOnePacket, sendToGlasses)" to
                    WriteHelperBodies.PINNED.all { (signature, body) ->
                        WriteHelperBodies.normalized(memberOf(c, signature)) == body
                    },
            )
        return checks.filterValues { !it }.keys.toList()
    }

    /** The [PacketUses] rules over comment-free `G2.kt` [c] and the comment-free other main sources [others]. */
    private fun packetRuleViolations(
        c: String,
        others: List<String>,
    ): List<String> {
        val builders = Regex("""sendManager\.buildPackets\(""").findAll(c).map { memberAt(c, it.range.first) }.toList()
        val checks =
            mapOf(
                "a buildPackets member uses packets, packet or targetChar beyond bind, loop and write" to
                    builders.all { PacketUses.strayUses(it).isEmpty() },
                "a buildPackets member names a write characteristic or .value beyond the targetChar bind and write" to
                    builders.all { PacketUses.characteristicUses(it).isEmpty() },
                "a main source declares an extension named like a word of a pinned write body" to
                    PacketUses.shadowing(others + c, WriteHelperBodies.PINNED.values).isEmpty(),
                "a main source has a typealias or an import alias" to PacketUses.aliases(others + c).isEmpty(),
                "a backtick-quoted identifier outside comments in another main source" to
                    others.none { backtick.containsMatchIn(it) },
            )
        return checks.filterValues { !it }.keys.toList()
    }

    private fun writeToOk(c: String): Boolean {
        val onePacket = memberOf(c, "private fun writeOnePacket(")
        val args = Regex("""writeTo\((?:right|left)WriteChar, (?:right|left)Gatt, packet, null\)""")
        return calls("writeTo", c).size == 2 &&
            args.findAll(onePacket).count() == 2 &&
            onePacket.contains("(packet: ByteArray, left: Boolean, right: Boolean)") &&
            memberOf(c, "private fun writeTo(").contains("packet: ByteArray")
    }

    private fun writeOnePacketOk(c: String): Boolean {
        val burst = memberOf(c, "private fun sendToGlasses(")
        val args = listOf("writeOnePacket(packets[0], left, right)", "writeOnePacket(packets[i], left, right)")
        return calls("writeOnePacket", c).size == 2 &&
            args.all { burst.split(it).size == 2 } &&
            burst.contains("packets: List<ByteArray>")
    }

    /** A member that binds `packets` once, to a whole `buildPackets` statement, and nowhere else. */
    private fun bindsOnce(member: String): Boolean {
        val bound = fromBuilder.findAll(member).toList()
        return bound.size == 1 &&
            wholeStatement(member, bound.single().range.last + 1) &&
            packetsAssigned.findAll(member).count() == 1
    }

    private fun sendArgumentsOk(c: String): Boolean =
        calls("sendToGlasses", c).all { send ->
            val from = send.range.last + 1
            val argument = c.substring(from).trimStart()
            val named = argument.startsWith("packets,") || argument.startsWith("packets)")
            val builder = "sendManager.buildPackets("
            val inline = argument.startsWith(builder) && builderAlone(c, c.indexOf(builder, from) + builder.length)
            inline || (named && bindsOnce(memberAt(c, send.range.first)))
        }

    private fun valueAssignmentsOk(c: String): Boolean {
        val found = VALUE_SET.findAll(c).map { it.groupValues[1] to it.groupValues[2] }
        val switch = "BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE"
        val expected =
            listOf("char" to "packet", "descriptor" to switch, "targetChar" to "packet", "targetChar" to "packet")
        return found.sortedBy { it.first }.toList() == expected && count(BARE_VALUE_SET, c) == 0
    }

    private fun loopsOk(c: String): Boolean =
        Regex("""targetChar\.value = packet""").findAll(c).all { site ->
            val around = memberAt(c, site.range.first)
            around.contains("for (packet in packets)") && bindsOnce(around)
        }

    const val SEND_CALLS = 12
    const val BUILD_CALLS = 14
    const val PACKET_OVERWRITE =
        """copyInto\s*\(\s*packet|arraycopy\s*\([^)]*packet|""" +
            """packets?\s*\[[^\]]*\]\s*(?:\[[^\]]*\])?\s*[-+|&]?=(?!=)"""
    const val BARE_VALUE_SET = """(?<![\w.])(?<!val )(?<!var )value\s*\+?=(?!=)"""
    val VALUE_SET = Regex("""(\w+)(?:\?|!!)?\.value\s*\+?=(?!=)\s*(\S+)""")

    /** A next line that continues the expression of the line before (Kotlin joins these). */
    val CONTINUATION = Regex("""^(?:\?|\.|\+|-|\*|/|%|&&|\|\||:|as\b|to\b|plus\b)""")
    const val DESCRIPTOR_BLOCK =
        """gatt\.setCharacteristicNotification\(characteristic, true\)\s*""" +
            """val descriptor = characteristic\.getDescriptor\(G2BLE\.CLIENT_CHARACTERISTIC_CONFIG\)\s*""" +
            """if \(descriptor != null\) \{\s*""" +
            """descriptor\.value = BluetoothGattDescriptor\.ENABLE_NOTIFICATION_VALUE\s*""" +
            """gatt\.writeDescriptor\(descriptor\)\s*\}"""
}

/** The write sites, connect sites and gate counts of `G2.kt` ([G2Structure]). */
class GlassesSourceStructureTest {
    private val source = G2Structure.source

    private fun body(name: String): String {
        val from = source.indexOf("fun $name(")
        assertTrue(from >= 0, name)
        val next = Regex("\\n    (override |private )?fun ").find(source, from + 1)?.range?.first ?: source.length
        return G2Structure.code(source.substring(from, next))
    }

    @Test
    fun `every GATT write goes through the gate and every connect through the shim`() {
        assertEquals(emptyList<String>(), G2Structure.violations(source))
    }

    @Test
    fun `the token count stays as a tripwire, a change needs the expected value and the docs together`() {
        val token = Regex("writeCharacteristic|writeDescriptor|sendToGlasses\\(|buildPackets")
        assertEquals(38, source.lines().count { token.containsMatchIn(it) })
    }

    @Test
    fun `planted breaks of the write, caller, descriptor, connect and gate structure are caught`() {
        val switch = "descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE"
        val planted =
            listOf(
                source + "\nfun x(g: G, c: C) { g.writeCharacteristic(c) }\n",
                source + "\nfun y() { EvenBLETransport.buildPackets(1, 2, ByteArray(0), false) }\n",
                source.replace(switch, "descriptor.value = byteArrayOf(1)"),
                source.replace(switch, "$switch\n            descriptor.value = byteArrayOf(1)"),
                source + "\nfun z(d: D) { d.connectGatt(c, false, cb) }\n",
                source.replace("if (!${G2Structure.GATE_CALL}) return emptyList(); ", ""),
            )
        for (text in planted) assertTrue(G2Structure.violations(text).isNotEmpty())
    }

    @Test
    fun `disconnect nulls both clients and raises the veto first, connectById lowers it`() {
        val disconnect = body("disconnect")
        assertTrue(disconnect.contains("leftGatt?.close(); leftGatt = null"))
        assertTrue(disconnect.contains("rightGatt?.close(); rightGatt = null"))
        val raised = disconnect.indexOf("DriverHooks.linkClosed = true")
        assertTrue(raised in 0 until disconnect.indexOf("clearDisplay()"))
        assertEquals(1, G2Structure.count("""DriverHooks\.linkClosed = true""", source))
        assertEquals(1, G2Structure.count("""DriverHooks\.linkClosed = false""", source))
        assertTrue(body("connectById").contains("DriverHooks.linkClosed = false"))
    }
}
