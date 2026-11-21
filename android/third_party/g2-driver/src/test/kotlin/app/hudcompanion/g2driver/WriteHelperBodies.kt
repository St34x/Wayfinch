// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

/**
 * The expected bodies of the vendored write helpers for [GlassesSourceStructureTest]: comment-free and
 * whitespace-normalised (`#` stands for a dollar sign; the text wraps at any space). Any added, removed or changed
 * statement fails the test, whatever form a post-gate packet change takes (security gate T1.315b, S1). A re-sync that
 * changes one of them updates this text after reading the new body.
 */
internal object WriteHelperBodies {
    /** [text] with every run of whitespace as one space, trimmed: the bodies are compared on this. */
    fun normalized(text: String): String = text.trim().split(Regex("""\s+""")).joinToString(" ")

    /** Signature start of each helper in `G2.kt` -> its expected normalised member text. */
    val PINNED: Map<String, String> =
        mapOf(
            "private fun writeTo(" to
                """
                private fun writeTo(
                char: BluetoothGattCharacteristic?,
                gatt: BluetoothGatt?,
                packet: ByteArray,
                leg: String?
                ) {
                if (char == null || gatt == null) return
                char.value = packet
                char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                var ok = false
                for (attempt in 0 until 5) {
                ok = gatt.writeCharacteristic(char)
                bgcapNoteWriteResult(ok)
                if (ok) break
                if (attempt < 4) Thread.sleep(BLE_PACKET_GAP_MS)
                }
                if (leg != null) {
                Bridge.log("G2/FILE: write #leg #{packet.size}B ->
                #{if (ok) "queued" else "DROPPED (stack busy)"}")
                }
                }
                """,
            "private fun writeOnePacket(" to
                """
                private fun writeOnePacket(packet: ByteArray, left: Boolean, right: Boolean) {
                if (right) writeTo(rightWriteChar, rightGatt, packet, null)
                if (left) writeTo(leftWriteChar, leftGatt, packet, null)
                }
                """,
            "private fun sendToGlasses(" to
                """
                private fun sendToGlasses(
                packets: List<ByteArray>,
                left: Boolean = false,
                right: Boolean = true
                ) {
                if (packets.isEmpty()) return
                val expectedLeft = leftGatt
                val expectedRight = rightGatt
                fun connectionIsCurrent() = (!left || leftGatt === expectedLeft) &&
                (!right || rightGatt === expectedRight)
                if (packets.size == 1) {
                bleWriteExecutor.execute { if (connectionIsCurrent()) writeOnePacket(packets[0], left, right) }
                return
                }
                bleWriteExecutor.execute {
                for (i in packets.indices) {
                if (!connectionIsCurrent()) return@execute
                writeOnePacket(packets[i], left, right)
                if (i < packets.size - 1) {
                try {
                Thread.sleep(BLE_PACKET_GAP_MS)
                } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return@execute
                }
                }
                }
                }
                }
                """,
        ).mapValues { (_, text) -> normalized(text.replace('#', '$')) }
}
