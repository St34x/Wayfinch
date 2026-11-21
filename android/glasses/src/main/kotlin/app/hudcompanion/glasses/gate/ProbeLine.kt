// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.DriverHooks
import java.util.Locale

/**
 * T1.458 display-state probe (the glasses-mirror survey of 2026-11-15, its section 7): one line per inbound frame on
 * the read-only services 0x0D, 0x01, 0x04, 0x0E and 0x81 with the arm, the size, the decoded fields of the payload
 * and the top-level field numbers (`b` = a length-delimited field); for 0x09 only command 3 (DEVICE_SEND_TO_APP), with
 * field numbers and no values. Every other service gives no line.
 *
 * T1.460: the decoded fields replace the hex the log mask turned into `<hex>` / `<address>`: `number=value` for a
 * varint, `number={...}` for a length-delimited field that reads as a message (one level of fields, recursively),
 * `number:b<length>` for one that does not (its bytes never shown). These services carry numbers and enums, no user
 * text. Only the fields that end within the first [MAX_BYTES] bytes are shown; a `+` marks a longer payload. The log
 * mask still replaces a value of exactly 12 or of 16 and more digits (it reads as an address or a hex run).
 */
internal object ProbeLine {
    const val MAX_BYTES = 64
    private const val SETTINGS = 0x09
    private const val SEND_TO_APP = 3L
    private const val DASHBOARD = 0x01
    private const val DISPLAY_WAKE = 0x04
    private const val DISPLAY_STATE = 0x0D
    private const val WIDGETS = 0x0E
    private const val CASE_INFO = 0x81
    private val HEX_SERVICES = setOf(DISPLAY_STATE, DASHBOARD, DISPLAY_WAKE, WIDGETS, CASE_INFO)

    /** The services the driver hands to the probe ([DriverHooks.PROBE_SERVICES]). */
    val SERVICES: Set<Int> = HEX_SERVICES + SETTINGS

    fun of(
        serviceId: Int,
        payload: ByteArray,
        arm: String,
    ): String? {
        val fields = ProtoFields.read(payload)
        val head = "probe: in arm=$arm sid=0x%02X".format(Locale.ROOT, serviceId)
        val command = fields?.firstOrNull()
        val sendToApp = serviceId == SETTINGS && command != null && command.isVarint(1) && command.value == SEND_TO_APP
        val line =
            if (serviceId in HEX_SERVICES) {
                "$head bytes=${payload.size} decoded=${decoded(payload)} fields=${numbers(fields)}"
            } else {
                "$head cmd=3 bytes=${payload.size} fields=${numbers(fields)}"
            }
        return line.takeIf { serviceId in HEX_SERVICES || sendToApp }
    }

    /** The fields that end within the first [MAX_BYTES] bytes, rendered; `+` when the payload is longer. */
    private fun decoded(payload: ByteArray): String {
        val shown = payload.copyOf(minOf(payload.size, MAX_BYTES))
        val fields = (shown.size downTo 0).firstNotNullOf { ProtoFields.read(shown.copyOf(it)) }
        val text = fieldsText(fields)
        return if (payload.size > MAX_BYTES) "$text+" else text
    }

    private fun fieldsText(fields: List<ProtoField>): String = fields.joinToString(",", transform = ::fieldText)

    private fun fieldText(field: ProtoField): String {
        val bytes = field.bytes ?: return "${field.number}=${field.value}"
        val inner = ProtoFields.read(bytes)
        return if (inner == null) "${field.number}:b${bytes.size}" else "${field.number}={${fieldsText(inner)}}"
    }

    private fun numbers(fields: List<ProtoField>?): String =
        fields?.joinToString(",") { field -> field.number.toString() + if (field.bytes != null) "b" else "" } ?: "?"
}

/** The driver's probe sink: one [ProbeLine] per frame while [owns] (the adapter's hooks are current), to [log]. */
internal class ProbeTap(
    private val log: (String) -> Unit,
    private val owns: () -> Boolean,
) : DriverHooks.ProbeSink {
    override fun frame(
        serviceId: Int,
        payload: ByteArray,
        arm: String,
    ) {
        if (owns()) ProbeLine.of(serviceId, payload, arm)?.let(log)
    }
}
