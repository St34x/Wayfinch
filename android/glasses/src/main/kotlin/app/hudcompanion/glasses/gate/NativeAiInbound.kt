// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.text.log.GlassesLog
import app.hudcompanion.glasses.text.log.MaskingLog

/**
 * The inbound half of the native AI window: every `0x07` payload the vendored driver reads gets one content-free line
 * ([NativeAiFrameLine]: arm, command, status, magic, size, the shapes of fields nobody reads) and goes through
 * [NativeAiDecoder]; only the typed [NativeAiEvent] it yields is passed on to [out]. A payload the decoder does not
 * know is dropped after its content-free log line; no payload bytes or text leave this class.
 */
public class NativeAiInbound(
    log: GlassesLog,
    private val out: (NativeAiEvent) -> Unit,
) : DriverHooks.NativeAiSink {
    private val decoder = NativeAiDecoder(log)
    private val lines = MaskingLog(log)

    override fun accept(payload: ByteArray): Unit = accept(payload, DriverHooks.UNKNOWN_ARM)

    override fun accept(
        payload: ByteArray,
        arm: String,
    ) {
        lines.line(NativeAiFrameLine.of(arm, payload))
        decoder.decode(payload)?.let(out)
    }
}
