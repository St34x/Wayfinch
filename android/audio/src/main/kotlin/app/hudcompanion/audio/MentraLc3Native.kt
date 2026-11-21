// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio

import com.mentra.lc3Lib.Lc3Cpp

/**
 * [Lc3Native] over `com.mentraglass:lc3Lib:3.3.0-dev.595` (T1.453), the same pinned AAR (sha256 in
 * gradle/verification-metadata.xml) whose decode spike S42 played to the operator on 2026-11-02 (layout V1). Its
 * class loads its own native library (Google liblc3, Apache-2.0, set up for 10 ms frames at 16 kHz); `decodeLC3`
 * with a frame size of [Lc3Packets.FRAME_BYTES] gives little-endian s16 PCM. The only place that names the library.
 */
public class MentraLc3Native : Lc3Native {
    override fun open(): Long = Lc3Cpp.initDecoder()

    override fun decode(
        handle: Long,
        frame: ByteArray,
    ): ByteArray? = Lc3Cpp.decodeLC3(handle, frame, Lc3Packets.FRAME_BYTES)

    override fun free(handle: Long): Unit = Lc3Cpp.freeDecoder(handle)
}
