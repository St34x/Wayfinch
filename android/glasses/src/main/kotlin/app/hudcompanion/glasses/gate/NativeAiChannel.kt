// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.LinkHooks
import app.hudcompanion.glasses.port.NativeAiLink
import kotlinx.coroutines.flow.Flow

/**
 * [NativeAiLink] of one `G2GlassesText` (T1.443). The send is the only way for the app to put a `0x07` frame on the
 * glasses: a copy of the payload is judged by the same [FrameGuard] rows that gate the driver, a denied frame goes to
 * the driver not at all (one `DENY` line, no payload bytes), an allowed one goes through the [NativeAiWriter] and then
 * through the installed gate once more (that gate writes the `ALLOW` line). [writer] gives the driver's writer only
 * while the adapter owns the hooks, is connected and has not failed a pin write, and null otherwise: then nothing is
 * judged and nothing is sent.
 */
internal class NativeAiChannel(
    private val tap: MicTap,
    override val events: Flow<NativeAiEvent>,
    private val writer: () -> NativeAiWriter?,
    private val log: (String) -> Unit,
) : NativeAiLink {
    private val guard = FrameGuard()

    override val micAccepted: Long get() = tap.accepted
    override val micDropped: Long get() = tap.dropped

    override fun micPackets(): Flow<ByteArray> = tap.packets()

    /** T1.461: the driver's 0xE0:12 window heartbeat runs while the app's Even AI window is open (LinkHooks). */
    override fun window(open: Boolean) {
        LinkHooks.aiWindow = open
        log("nativeai: page_beat window=$open")
    }

    override fun send(payload: ByteArray): Boolean {
        val target = writer() ?: return false
        val frame = payload.copyOf() // judged and written are one array: the caller cannot change it in between
        val decision = guard.decide(NativeAiRow.SERVICE, frame)
        if (!decision.allowed) log(decision.line)
        return decision.allowed && write(target, frame)
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException") // a failed write is "not sent"; Errors go on
    private fun write(
        target: NativeAiWriter,
        frame: ByteArray,
    ): Boolean =
        try {
            target.write(frame)
            true
        } catch (_: Exception) {
            false
        }
}
