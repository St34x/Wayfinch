// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The packet-use, shadow and characteristic rules of [PacketUses] over `G2.kt`, through [G2Structure.violations]:
 * every planted break is caught, and the unchanged module passes. Planted texts are built at run time.
 */
class PacketUseRulesTest {
    private val source = G2Structure.source

    /** [source] with [added] as the body of one more private member of `G2`, before `sendEvenHubCommand`. */
    private fun withMember(added: String): String =
        source.replace(
            "    private fun sendEvenHubCommand(",
            "    private fun planted() { $added }\n\n    private fun sendEvenHubCommand(",
        )

    /** The planted line of [text]: the added member, or the changed line of an existing member. */
    private fun plantName(text: String): String =
        text.lines().firstOrNull { "planted()" in it } ?: (text.lines() - source.lines().toSet()).joinToString(" | ")

    /** The plants of [planted] (as `G2.kt`, beside [others]) that no rule catches, by their planted line. */
    private fun survivors(
        planted: List<String>,
        others: List<String> = G2Structure.otherSources,
    ): List<String> = planted.filter { G2Structure.violations(it, others).isEmpty() }.map { plantName(it) }

    @Test
    fun `a write whose bytes do not come from buildPackets is caught, whichever helper it goes through`() {
        val raw = "byteArrayOf(0x08, 0x06)"
        val viaExecutor =
            "bleWriteExecutor.execute { rightWriteChar?.value = $raw; rightGatt?.writeCharacteristic(rightWriteChar) }"
        val planted =
            listOf(
                withMember("writeOnePacket($raw, true, true)"),
                withMember("writeTo(rightWriteChar, rightGatt, $raw, null)"),
                withMember("sendToGlasses(listOf($raw))"),
                withMember("val packets = listOf($raw); sendToGlasses(packets)"),
                withMember(viaExecutor),
                withMember("rightWriteChar?.setValue($raw)"),
            ) + indirectPlants(raw)
        assertEquals(emptyList<String>(), survivors(planted), "planted writes that pass")
        assertEquals(emptyList<String>(), G2Structure.violations(withMember("")))
    }

    /** References, quotes, reflection, extended bindings, packet overwrites, safe-call/apply sets, spaced calls. */
    private fun indirectPlants(raw: String): List<String> {
        val inHubCommand = "                reserveFlag = true\n            )\n        sendToGlasses(packets)"
        val extendedHub = inHubCommand.replace("            )\n", "            ) + listOf($raw)\n")
        val onePacket = "private fun writeOnePacket(packet: ByteArray, left: Boolean, right: Boolean) {"
        val fileBinding = "val packets = sendManager.buildPackets(serviceId, payload, reserveFlag = false)"
        val inline = "payload = uiSettW.toByteArray(),\n                reserveFlag = true\n            )\n        )"
        val extendedInline = inline.replace("            )\n        )", "            ) + listOf($raw)\n        )")
        return listOf(
            withMember("val w = ::writeOnePacket; w($raw, true, true)"),
            withMember("val w = ::writeTo; w(rightWriteChar, rightGatt, $raw, null)"),
            withMember("`writeTo`(rightWriteChar, rightGatt, $raw, null)"),
            source.replace(fileBinding, "$fileBinding + listOf($raw)"),
            source.replace(inHubCommand, extendedHub),
            source.replace(fileBinding, "$fileBinding\n            .plus(listOf($raw))"),
            source.replace(onePacket, "$onePacket\n        $raw.copyInto(packet)"),
            source.replace(onePacket, "$onePacket\n        packet[0] = 0x08"),
            withMember("javaClass.getDeclaredMethod(\"writeOnePacket\").invoke(this, $raw, true, true)"),
            source.replace(inline, extendedInline),
            withMember("rightWriteChar?.value = $raw"),
            withMember("rightWriteChar!!.value = $raw"),
            withMember("rightWriteChar?.apply { value = $raw }"),
            withMember("writeOnePacket ($raw, true, true)"),
            withMember("rightGatt?.writeCharacteristic (rightWriteChar)"),
        ) + packetMutations()
    }

    /** Post-gate mutations of a gated packet that use no `=` on `packet[...]` (security gate T1.315b, S1, v1-v5). */
    private fun packetMutations(): List<String> {
        val onePacket = "private fun writeOnePacket(packet: ByteArray, left: Boolean, right: Boolean) {"
        val empty = "if (packets.isEmpty()) return"
        return listOf(
            "packet.fill(8)",
            "packet.set(0, 8)",
            "byteArrayOf(8).copyInto(destination = packet)",
            "val p = packet; p[0] = 8",
        ).map { source.replace(onePacket, "$onePacket\n        $it") } +
            source.replace(empty, "$empty\n        packets[0].fill(8)") + loopMutations()
    }

    /** The same outside the pinned bodies: the two write loops, a caller, an `indices` shadow (r3 R3-S1, S1). */
    private fun loopMutations(): List<String> {
        val fileBinding = "val packets = sendManager.buildPackets(serviceId, payload, reserveFlag = false)"
        val menu =
            listOf("serviceId = ServiceID.MENU.value,", "payload = payload,", "reserveFlag = true")
                .joinToString("\n" + " ".repeat(16), postfix = "\n")
        return listOf(
            inFileLoop("packet.fill(8)"),
            inNotifyLoop("packet.fill(8)"),
            inFileLoop("val p = packet; p[0] = 8"),
            inNotifyLoop("byteArrayOf(8).copyInto(destination = packet)"),
            inNotifyLoop("packet.set(0, 8)"),
            source.replace(fileBinding, "$fileBinding\n        packets[0].fill(8)"),
            source.replace("$menu            )\n", "$menu            )\n        packets[0].fill(8)\n"),
            source.replace("$menu            )\n", "$menu            )\n        packets.forEach { it.fill(8) }\n"),
            asMember(SHADOW),
            "$source\n$SHADOW\n",
        )
    }

    private fun inFileLoop(line: String): String = source.replace(FILE_LOOP, "                $line\n$FILE_LOOP")

    private fun inNotifyLoop(line: String): String =
        source.replace(NOTIFY_LOOP, "                    $line\n$NOTIFY_LOOP")

    /** [source] with [declaration] as a member of `G2`, before `sendEvenHubCommand`. */
    private fun asMember(declaration: String): String =
        source.replace("    private fun sendEvenHubCommand(", "    $declaration\n\n    private fun sendEvenHubCommand(")

    /** [source] with [lines] at its top level: [imports] after the package line, the rest at the end. */
    private fun atTopLevel(
        lines: String,
        imports: String = "",
    ): String {
        val pkg = "package app.hudcompanion.g2driver.sgcs\n"
        return source.replaceFirst(pkg, "$pkg$imports") + "\n$lines\n"
    }

    @Test
    fun `an extension named like a pinned word is caught over every receiver spelling and source`() {
        val getter = ": IntRange get() = 0 until size"
        val sgcsFile = "package app.hudcompanion.g2driver.sgcs\n\ninternal val <T> List<T>.`indices`$getter\n"
        val planted =
            listOf(
                atTopLevel("val <T> List<T>.idx$getter", "import app.hudcompanion.g2driver.sgcs.idx as indices\n"),
                atTopLevel("private typealias bl = List<ByteArray>\nprivate val bl.indices$getter"),
                atTopLevel("private typealias bytes<T> = List<T>\nval <T> bytes<T>.indices$getter"),
                asMember("private val <T> (List<T>).indices$getter"),
                atTopLevel("private val <T> (List<T>).indices$getter"),
            )
        val inOtherFile = G2Structure.otherSources + sgcsFile
        val fromFile = survivors(listOf(source), inOtherFile).map { "other file: " + sgcsFile.lines()[2] }
        assertEquals(emptyList<String>(), survivors(planted) + fromFile, "planted shadows that pass")
        assertEquals(emptyList<String>(), G2Structure.violations(source), "the unchanged module")
    }

    /** [source] with [line] right after `targetChar.value = packet` of the file loop or the notification loop. */
    private fun afterWrite(
        notify: Boolean,
        line: String,
    ): String {
        val indent = " ".repeat(if (notify) NOTIFY_INDENT else FILE_INDENT)
        val write = "\n${indent}targetChar.value = packet\n"
        return source.replace(write, "$write$indent$line\n")
    }

    @Test
    fun `a change through a write characteristic in a buildPackets member is caught in both loops`() {
        val planted =
            listOf(
                afterWrite(notify = true, "rightWriteChar?.value?.fill(8)"),
                afterWrite(notify = false, "rightFileWriteChar!!.value.fill(8)"),
                afterWrite(notify = true, "System.arraycopy(byteArrayOf(8), 0, rightWriteChar!!.value, 0, 1)"),
                afterWrite(notify = true, "rightWriteChar?.value?.set(0, 8)"),
                afterWrite(notify = false, "rightFileWriteChar?.value?.fill(8)"),
                afterWrite(notify = false, "    .also { it.fill(8) }"),
            )
        assertEquals(emptyList<String>(), survivors(planted), "planted characteristic changes that pass")
        assertEquals(emptyList<String>(), G2Structure.violations(source), "the unchanged module")
    }

    private companion object {
        const val FILE_LOOP = "                if (rightGatt !== targetGatt) throw"
        const val NOTIFY_LOOP = "                    if (epoch != notificationEpoch || targetGatt !== rightGatt)"
        const val FILE_INDENT = 16
        const val NOTIFY_INDENT = 20
        const val SHADOW = "private val <T> List<T>.indices: IntRange get() = 0 until size"
    }
}
