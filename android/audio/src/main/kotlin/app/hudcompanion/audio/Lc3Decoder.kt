// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio

/**
 * Decodes LC3 frames to PCM (T1.444; the real library sits behind this interface, T1.365, T1.453). One instance holds
 * the decoder state of one audio stream: call [decode] in packet order, from one thread at a time, and [close] it when
 * the stream ends. Pure: no Android type.
 */
public interface Lc3Decoder : AutoCloseable {
    /**
     * PCM of one frame of [Lc3Packets.FRAME_BYTES] bytes: [PCM_BYTES_PER_FRAME] bytes of signed 16-bit little-endian
     * mono at 16 kHz (the Soniox input format), or null when the frame cannot be decoded (the caller skips it).
     * A frame of another size is a caller bug: [IllegalArgumentException]. After [close]: [IllegalStateException].
     */
    public fun decode(frame: ByteArray): ByteArray?

    public companion object {
        /** 10 ms at 16 kHz = 160 samples of 2 bytes. */
        public const val PCM_BYTES_PER_FRAME: Int = 320
    }
}
