// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/**
 * Inbound `0x07` frames at the sizes the operator's glasses sent with APK 5153 (log export of 2026-11-15): WAKE_UP 20
 * bytes and the window's close 14 bytes, both with top-level fields
 * `[1, 2, 3, 14]`. The log names the field numbers and sizes only, not the bytes, so each is built in the two shapes
 * a field 14 can have at that size: length-delimited (`72 len ...`) and varint (`70 ...`). [FIELD14_SECRET] and
 * [FIELD14_VARINT] are the field-14 values; no log line may ever show them.
 */
internal object RealFrames {
    class Frame(
        val name: String,
        val magic: Int,
        val bytes: ByteArray,
    )

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /** Ten ASCII bytes "SECRET-147" in field 14 of the length-delimited WAKE_UP. */
    val FIELD14_SECRET: ByteArray = "SECRET-147".encodeToByteArray()

    /** The value of the varint field 14 of the 14-byte close: `80 80 80 80 01` = 2^28 (5 bytes on the wire). */
    const val FIELD14_VARINT: Long = 268_435_456L

    private val head = bytes(0x08, 0x01, 0x10, 0x2A) // CTRL, magic 0x2A
    private val ctrlWake = bytes(0x1A, 0x02, 0x08, 0x01)
    private val ctrlExit = bytes(0x1A, 0x02, 0x08, 0x03)
    private val lenField14 = bytes(0x72, 0x0A) + FIELD14_SECRET // 12 bytes
    private val longVarint14 = bytes(0x70) + ByteArray(9) { 0xFF.toByte() } + bytes(0x01) // 11 bytes

    private val head200 = bytes(0x08, 0x01, 0x10, 0xC8, 0x01) // CTRL, magic 200 (two varint bytes)

    val WAKE_UPS: List<Frame> =
        listOf(
            Frame("wake, field 14 length-delimited", 0x2A, head + ctrlWake + lenField14),
            Frame("wake, magic 200, field 14 varint", 200, head200 + ctrlWake + longVarint14),
            Frame("wake, field 14 before the CTRL sub-message", 0x2A, head + lenField14 + ctrlWake),
        )

    val CLOSES: List<Frame> =
        listOf(
            Frame("close, field 14 length-delimited", 0x2A, head + ctrlExit + bytes(0x72, 0x04, 1, 2, 3, 4)),
            Frame("close, field 14 varint", 0x2A, head + ctrlExit + bytes(0x70, 0x80, 0x80, 0x80, 0x80, 0x01)),
        )
}
