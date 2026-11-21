// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/**
 * The payload check of the one row that needs more than its command, the mic row `0xE0:15` (AUDIO_CONTROL): it passes
 * only as the driver's own mic on / mic off message, in its byte order: field 1 = 15 (`08 0F`), field 2 = any varint
 * of at most 10 bytes (the magic random), then one field 18 of length 2 holding `08 00` (off) or `08 01` (on), and
 * nothing after it. Every other payload of the row is denied; no other row is touched.
 */
internal object MicRow {
    private const val HUB = 0xE0
    private const val AUDIO_CONTROL = 15
    private const val TAG_COMMAND = 0x08 // field 1, varint
    private const val TAG_MAGIC = 0x10 // field 2, varint
    private const val TAG_AUDIO_LOW = 0x92 // field 18, length-delimited: tag 146 as the varint 92 01
    private const val TAG_AUDIO_HIGH = 0x01
    private const val AUDIO_LENGTH = 2
    private const val TAG_ENABLE = 0x08 // field 1 of the audio message, varint
    private const val MIC_OFF = 0
    private const val MIC_ON = 1
    private const val MAX_VARINT_BYTES = 10
    private const val TOP_BYTE_MAX = 1 // the tenth byte of a 64-bit varint holds one bit
    private const val BYTE_MASK = 0xFF
    private const val MORE_BIT = 0x80

    private val head = intArrayOf(TAG_COMMAND, AUDIO_CONTROL, TAG_MAGIC)
    private val audioField = intArrayOf(TAG_AUDIO_LOW, TAG_AUDIO_HIGH, AUDIO_LENGTH, TAG_ENABLE)

    /** True unless ([serviceId], [command]) is the mic row and [payload] is not exactly a mic on or mic off. */
    fun admits(
        serviceId: Int,
        command: Int,
        payload: ByteArray,
    ): Boolean = serviceId != HUB || command != AUDIO_CONTROL || isOnOrOff(payload)

    private fun isOnOrOff(payload: ByteArray): Boolean {
        val afterMagic = if (matches(payload, 0, head)) varintEnd(payload, head.size) else null
        return afterMagic != null && endsWithState(payload, afterMagic)
    }

    /** From [from]: field 18 with `08`, then one state byte 0 or 1 as the last byte of the payload. */
    private fun endsWithState(
        payload: ByteArray,
        from: Int,
    ): Boolean =
        payload.size == from + audioField.size + 1 &&
            matches(payload, from, audioField) &&
            payload.last().toInt() in MIC_OFF..MIC_ON

    private fun matches(
        payload: ByteArray,
        from: Int,
        expected: IntArray,
    ): Boolean =
        from + expected.size <= payload.size &&
            expected.indices.all { (payload[from + it].toInt() and BYTE_MASK) == expected[it] }

    /** The index after a varint of at most 10 bytes that fits 64 bits, starting at [from]; null otherwise. */
    private fun varintEnd(
        payload: ByteArray,
        from: Int,
    ): Int? {
        val last =
            (from until minOf(payload.size, from + MAX_VARINT_BYTES))
                .firstOrNull { (payload[it].toInt() and MORE_BIT) == 0 }
        val tenth = last != null && last - from == MAX_VARINT_BYTES - 1
        val tooWide = tenth && (payload[from + MAX_VARINT_BYTES - 1].toInt() and BYTE_MASK) > TOP_BYTE_MAX
        return if (last == null || tooWide) null else last + 1
    }
}
