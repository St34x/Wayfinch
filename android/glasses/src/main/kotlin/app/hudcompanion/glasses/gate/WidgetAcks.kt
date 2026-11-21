// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/**
 * What [WidgetRun] reads from an inbound `0x01` / `0x0C` payload (T1.457, spec widget-v1 section 5): the result code
 * of an ack and the package id of a command 3, each from the parsed [ProtoField]s.
 */
@Suppress("MagicNumber") // reason: the field numbers of the two ack layouts and of the command 3 body of the spec
internal object WidgetAcks {
    private const val PACKAGE_FIELD = 6
    private val RESULT_DASHBOARD = 3 to 2
    private val RESULT_QUICKLIST = 4 to 4

    /** The result code of an ack: `0x01` field 3.2, `0x0C` field 4.4; absent = 0 (OK). */
    fun resultCode(
        serviceId: Int,
        fields: List<ProtoField>?,
    ): Long {
        val (outer, inner) = if (serviceId == WidgetFrames.DASHBOARD) RESULT_DASHBOARD else RESULT_QUICKLIST
        val body = fields?.firstOrNull { it.number == outer }?.bytes ?: return 0L
        return varintOf(body, inner) ?: 0L
    }

    /** The package id of an inbound command 3 (field 6.1); 0 when absent. */
    fun packageId(fields: List<ProtoField>?): Long =
        fields?.firstOrNull { it.number == PACKAGE_FIELD }?.bytes?.let { varintOf(it, 1) } ?: 0L

    private fun varintOf(
        message: ByteArray,
        field: Int,
    ): Long? = ProtoFields.read(message)?.firstOrNull { it.isVarint(field) }?.value
}
