// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/**
 * The payload check of the display-settings write row `0x09:1` (DEVICE_RECEIVE_INFO, T1.462), from item 1 of "What
 * must change" in the display-controls survey of 2026-11-15: the frame is `{1: 1, 2: magic, 3: info}` in that order
 * and nothing else, and `info` holds exactly ONE sub-message (the firmware keeps only the last of two), which itself
 * holds exactly one varint:
 * - field 1 brightness: `{1: 0|1}` (auto) or `{2: 2..100}` (level; floor 2, the 0..100 scale of the references);
 * - field 2 height: `{1: 0..12}`; field 3 distance: `{1: 0..2}`;
 * - field 4 head-up: `{1: 0|1}` (switch) or `{2: 0..60}` (angle);
 * - field 6 silent mode: `{1: 0|1}`.
 * Everything else is denied: the brightness calibration fields 3 and 4, wear 5, page 7, killAllFeature 8, units 9,
 * gestures 10, hand 11, device control 12, any other field, a second sub-message or a second value. No other row is
 * touched: for every other service and command [admits] is true.
 */
internal object SettingsRow {
    private const val SERVICE = 0x09
    private const val RECEIVE_INFO = 1
    private const val MAGIC = 2
    private const val INFO = 3
    private const val TOP_FIELDS = 3
    private const val BRIGHTNESS = 1
    private const val HEIGHT = 2
    private const val DISTANCE = 3
    private const val HEAD_UP = 4
    private const val SILENT = 6
    private const val FIRST = 1
    private const val SECOND = 2
    private const val LEVEL_MIN = 2L
    private const val LEVEL_MAX = 100L
    private const val HEIGHT_MAX = 12L
    private const val DISTANCE_MAX = 2L
    private const val ANGLE_MAX = 60L

    private val switch = 0L..1L

    /** Sub-message field -> (value field -> allowed values): the only shapes that pass. */
    private val shapes: Map<Int, Map<Int, LongRange>> =
        mapOf(
            BRIGHTNESS to mapOf(FIRST to switch, SECOND to LEVEL_MIN..LEVEL_MAX),
            HEIGHT to mapOf(FIRST to 0L..HEIGHT_MAX),
            DISTANCE to mapOf(FIRST to 0L..DISTANCE_MAX),
            HEAD_UP to mapOf(FIRST to switch, SECOND to 0L..ANGLE_MAX),
            SILENT to mapOf(FIRST to switch),
        )

    /** True unless ([serviceId], [command]) is `0x09:1` and [payload] is not one of the shapes above. */
    fun admits(
        serviceId: Int,
        command: Int,
        payload: ByteArray,
    ): Boolean = serviceId != SERVICE || command != RECEIVE_INFO || isSetting(payload)

    private fun isSetting(payload: ByteArray): Boolean {
        val top = ProtoFields.read(payload)
        val framed =
            top != null &&
                top.size == TOP_FIELDS &&
                top[0].isVarint(FIRST) &&
                top[0].value == RECEIVE_INFO.toLong() &&
                top[1].isVarint(MAGIC) &&
                top[2].number == INFO
        val info = if (framed) top?.get(2)?.bytes else null
        return info != null && oneSetting(info)
    }

    /** [info] is one sub-message whose only field is one allowed varint. */
    private fun oneSetting(info: ByteArray): Boolean {
        val sub = ProtoFields.read(info)?.singleOrNull()
        val inner = sub?.bytes?.let(ProtoFields::read)?.singleOrNull()
        val allowed = sub?.let { shapes[it.number] }?.get(inner?.number)
        return inner != null && inner.bytes == null && allowed != null && inner.value in allowed
    }
}
