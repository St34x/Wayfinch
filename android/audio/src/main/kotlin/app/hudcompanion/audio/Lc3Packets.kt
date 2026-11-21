// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio

import java.util.concurrent.atomic.AtomicLong

/**
 * Cuts one glasses mic notification into its LC3 frames (T1.444). Layout V1, from the S42 run and the native-window
 * catalogue: a notification of 205 B is 5 frames of 40 B (10 ms, 16 kHz each) from byte 0, then a 5 B trailer (the last
 * trailer byte is a packet counter). The trailer is never read here. A 200 B packet (frames only) is accepted too.
 * Any other size is not this layout: it yields no frame and counts one drop in [dropped], so a layout mismatch is
 * visible instead of decoding to noise. Whether the Even AI window's audio has this layout is checked on the glasses
 * (S46), not here.
 *
 * Pure: no Android type, no I/O. [frames] may be called from the BLE callback thread; [dropped] is safe to read from
 * any thread.
 */
public class Lc3Packets {
    private val droppedCount = AtomicLong()

    /** Packets of a size that is not 200 B or 205 B since construction. */
    public val dropped: Long get() = droppedCount.get()

    /** The [FRAMES_PER_PACKET] frames of [packet] (copies, [FRAME_BYTES] each), or an empty list and a drop. */
    public fun frames(packet: ByteArray): List<ByteArray> {
        if (packet.size != FRAMES_ONLY_BYTES && packet.size != PACKET_BYTES) {
            droppedCount.incrementAndGet()
            return emptyList()
        }
        return List(FRAMES_PER_PACKET) { i -> packet.copyOfRange(i * FRAME_BYTES, (i + 1) * FRAME_BYTES) }
    }

    public companion object {
        /** One LC3 frame: 10 ms of 16 kHz mono audio. */
        public const val FRAME_BYTES: Int = 40

        /** Frames in one notification. */
        public const val FRAMES_PER_PACKET: Int = 5

        /** Frames only, no trailer. */
        public const val FRAMES_ONLY_BYTES: Int = FRAME_BYTES * FRAMES_PER_PACKET

        /** The notification as the glasses send it: frames, then a 5 B trailer. */
        public const val PACKET_BYTES: Int = FRAMES_ONLY_BYTES + 5
    }
}
