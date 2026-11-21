// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.glasses.gate.NativeAiEvent
import kotlinx.coroutines.flow.Flow

/**
 * The native AI window as the app sees it (T1.443): what the glasses sent on `0x07`, one `0x07` frame out, the glasses
 * mic. This file is the one place outside `gate/` where the public API of `:glasses` names raw bytes (a named row of
 * `DriverReachSourceTest`); a frame is built by the codec in `gate/`, never by the caller from loose bytes.
 */
public interface NativeAiLink {
    /** The decoded inbound `0x07` frames (WAKE_UP, ENTER, EXIT, ...); only while the adapter owns the driver hooks. */
    public val events: Flow<NativeAiEvent>

    /**
     * Sends one `0x07` payload. It goes out only if the link is up and the same FrameGuard rows that gate the driver
     * let it pass (CTRL, ASK, ANALYSE, REPLY, PROMPT, HEARTBEAT in exact shape; CONFIG and SKILL never). False = it
     * did not leave: link down, adapter released, frame denied, or the write failed. Nothing is queued for later.
     */
    public fun send(payload: ByteArray): Boolean

    /**
     * LC3 packets (at most 200 bytes) of the glasses mic. Collecting arms the stream, cancelling it disarms it; with no
     * collector every packet is dropped at the driver shim. One collector at a time. RAM only, never logged.
     */
    public fun micPackets(): Flow<ByteArray>

    /** Packets that reached a collector since the adapter was built; refused packets are not counted here. */
    public val micAccepted: Long

    /** Packets dropped at the tap: nobody collecting, hooks not owned, released, or a size no mic packet has. */
    public val micDropped: Long

    /**
     * The phone's Even AI window opened ([open] true, after ENTER) or ended (T1.461). While it is open the driver sends
     * the 0xE0:12 heartbeat on the right arm with no page of ours; the session calls it only while the setting
     * `link.native_ai_page_beat` is on, and always with false when the window ends. Default: nothing (fakes).
     */
    public fun window(open: Boolean) {}
}
