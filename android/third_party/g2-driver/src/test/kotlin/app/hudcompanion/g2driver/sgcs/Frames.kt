// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver.sgcs

/** Byte builders for glasses notifications: protobuf fields, an EvenHub touch payload and a transport frame. */
internal object Frames {
    const val HEADER = 0xAA
    const val HUB = 0xE0
    private const val CRC_BYTES = 2

    fun hex(text: String): ByteArray =
        text
            .replace(" ", "")
            .chunked(2)
            .map { it.toInt(16).toByte() }
            .toByteArray()

    fun varint(value: Long): ByteArray {
        val out = mutableListOf<Byte>()
        var rest = value
        while (rest.toULong() > 0x7FuL) {
            out += ((rest and 0x7F) or 0x80).toByte()
            rest = rest ushr 7
        }
        out += rest.toByte()
        return out.toByteArray()
    }

    fun lenField(
        field: Int,
        body: ByteArray,
    ): ByteArray = varint(((field shl 3) or 2).toLong()) + varint(body.size.toLong()) + body

    fun intField(
        field: Int,
        value: Long,
    ): ByteArray = varint((field shl 3).toLong()) + varint(value)

    /** An EvenHub OS_NOTIFY_EVENT_TO_APP payload whose SysEvent body is [sys]. */
    fun hub(sys: ByteArray): ByteArray = intField(1, 2) + lenField(13, lenField(3, sys))

    /**
     * One transport packet: header, sync id, payload length byte (the CRC trailer of a last packet included), packet
     * count, serial, service, status 0, then [payload] and, when [serial] equals [total], two CRC bytes (not checked).
     */
    fun packet(
        payload: ByteArray,
        service: Int = HUB,
        total: Int = 1,
        serial: Int = 1,
    ): ByteArray {
        val trailer = if (serial == total) ByteArray(CRC_BYTES) else ByteArray(0)
        val body = payload + trailer
        val head = intArrayOf(HEADER, 0x21, 0x01, body.size, total, serial, service, 0x00)
        return head.map { it.toByte() }.toByteArray() + body
    }
}
