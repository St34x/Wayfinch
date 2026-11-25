// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.port.CaseInfo

/**
 * The driver's `0x81` sink ([DriverHooks.case]): a raw payload that is a caseInfo ([CaseInfoDecode]) goes on to [sink]
 * as a typed [CaseInfo]; any other shape is left to the driver's own `0x81` handler, which runs after this call either
 * way. The raw bytes stay in this package, as the `0x07` frames do ([NativeAiInbound]).
 */
internal class CaseInbound(
    private val sink: (CaseInfo) -> Unit,
) : DriverHooks.CaseSink {
    override fun accept(payload: ByteArray) {
        CaseInfoDecode.of(payload)?.let(sink)
    }
}

/**
 * A caseInfo told from any other `0x81` payload by its shape: top-level fields 1 (varint, = CASE_INFO), 2 (varint,
 * the magic) and 3 (a message), and inside field 3 varints numbered 1..5 only. Our vendored driver (Mentra `G2.kt:82`)
 * names `0x81` EVEN_HUB_CTRL; neither driver sends a CTRL message and its handler only logs, and it still runs: this
 * decode sits beside it. Any other shape gives null.
 */
internal object CaseInfoDecode {
    private const val COMMAND = 1
    private const val CASE_INFO = 1L
    private const val BODY = 3
    private const val SOC = 1
    private const val CHARGE = 2
    private const val LID = 3
    private const val IN_CASE = 4
    private const val ERROR = 5
    private const val MAX_PERCENT = 100L

    fun of(payload: ByteArray): CaseInfo? =
        ProtoFields
            .read(payload)
            ?.let(::body)
            ?.let { inner -> ProtoFields.read(inner) }
            ?.takeIf { all -> all.all(::isCaseField) }
            ?.let { fields ->
                val inCase = (fields.valueOf(IN_CASE) ?: 0L) != 0L
                CaseInfo(
                    caseBattery = level(fields.valueOf(SOC), inCase),
                    charging = (fields.valueOf(CHARGE) ?: 0L) != 0L,
                    lidRaw = small(fields.valueOf(LID)),
                    inCase = inCase,
                    error = small(fields.valueOf(ERROR)),
                )
            }

    /**
     * proto3 leaves a zero soc out of the frame, so a caseInfo that reports the glasses in the case without
     * soc is a case at 0 %; one that does not report them in the case and carries no soc is no reading (out of the
     * case the glasses answer empty, Faceclaw `BleProtocol.kt:1685-1708`, read only). A soc above 100 is no reading.
     */
    private fun level(
        soc: Long?,
        inCase: Boolean,
    ): Int? = (soc ?: if (inCase) 0L else null)?.takeIf { it in 0L..MAX_PERCENT }?.toInt()

    /** One content-free line: the case's numbers and flags only (`-` for a left-out level). */
    fun line(info: CaseInfo): String =
        "glasses: case in_case=${flag(info.inCase)} lid_raw=${info.lidRaw} " +
            "case_battery=${info.caseBattery ?: "-"} case_charging=${flag(info.charging)} error=${info.error}"

    /** The field 3 bytes of a `{1: CASE_INFO, 2: magic, 3: {...}}` message; null for any other shape. */
    private fun body(top: List<ProtoField>): ByteArray? {
        val command = top.firstOrNull { it.number == COMMAND }
        val shaped = command != null && command.isVarint(COMMAND) && command.value == CASE_INFO
        return if (shaped && top.all(::isTopField)) top.singleOrNull { it.number == BODY }?.bytes else null
    }

    /** Fields 1 and 2 are varints, field 3 a message; nothing else. */
    private fun isTopField(field: ProtoField): Boolean =
        field.number in COMMAND..BODY && (field.bytes != null) == (field.number == BODY)

    private fun isCaseField(field: ProtoField): Boolean = field.bytes == null && field.number in SOC..ERROR

    /** The last value of field [number] (protobuf: the last one wins); null when left out. */
    private fun List<ProtoField>.valueOf(number: Int): Long? = lastOrNull { it.number == number }?.value

    private fun small(value: Long?): Int = (value ?: 0L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

    private fun flag(on: Boolean): Int = if (on) 1 else 0
}
