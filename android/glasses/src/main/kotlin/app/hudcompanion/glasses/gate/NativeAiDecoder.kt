// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.glasses.text.log.GlassesLog
import app.hudcompanion.glasses.text.log.MaskingLog

/** What the glasses send on service `0x07` that a session acts on. */
public sealed interface NativeAiEvent {
    /**
     * "Hey Even" or the Even AI menu: answer with ENTER within a few seconds. [magic] is the frame's field 2 (0 when
     * absent, the proto3 default); the phone echoes it in every frame of the turn (spec F6, open-g2-hub `even_ai.py`).
     */
    public data class WakeUp(
        public val magic: Int,
    ) : NativeAiEvent

    public data object Enter : NativeAiEvent

    /** The glasses closed the window (EXIT or their auto-exit timer). */
    public data object Exit : NativeAiEvent

    public data object StreamComplete : NativeAiEvent

    public data object Scroll : NativeAiEvent

    public data class HeartbeatEcho(
        public val count: Int,
    ) : NativeAiEvent
}

/**
 * Decodes inbound `0x07` payloads into [NativeAiEvent]s: CTRL (cmd 1, field 3 `{1 status}`: 1 WAKE_UP, 2 ENTER,
 * 3 EXIT), EVENT (cmd 8, its one sub-message in fields 3..13 `{1 type}`: 1 SCROLL, 2 STREAM_COMPLETE; the sub-message
 * field number is not in the research, so the one in that range is read), HEARTBEAT echo (cmd 9, field 11 `{1 count}`).
 * The sub-message is picked by its field number; any other field (the real WAKE_UP of his glasses carries a field 14)
 * and any inner field other than 1 is ignored, as protobuf readers do (Mentra `G2.kt` reads by number). Anything else
 * (other commands, unknown values, a sub-message twice, malformed bytes) gives null and one log line with the command
 * id and the byte count only, never the payload or its text.
 */
public class NativeAiDecoder(
    log: GlassesLog,
) {
    private val log = MaskingLog(log)

    public fun decode(payload: ByteArray): NativeAiEvent? {
        val fields = ProtoFields.read(payload)
        val command = fields?.let(::commandOf) ?: -1
        val event = fields?.let { eventOf(command, it) }
        if (event == null) log.line("nativeai: inbound ignored cmd=$command bytes=${payload.size}")
        return event
    }

    private fun eventOf(
        command: Int,
        fields: List<ProtoField>,
    ): NativeAiEvent? {
        val sub = subOf(command, fields)
        val value = sub?.bytes?.let(::innerValue) ?: return null
        return when (command) {
            NativeAiCommand.CTRL -> ctrl(value, magicOf(fields))
            NativeAiCommand.EVENT -> events[value]
            NativeAiCommand.HEARTBEAT -> heartbeat(value)
            else -> null
        }
    }

    private fun ctrl(
        value: Long,
        magic: Int,
    ): NativeAiEvent? =
        when (value) {
            NativeAiFrames.STATUS_WAKE_UP.toLong() -> NativeAiEvent.WakeUp(magic)
            NativeAiFrames.STATUS_ENTER.toLong() -> NativeAiEvent.Enter
            NativeAiFrames.STATUS_EXIT.toLong() -> NativeAiEvent.Exit
            else -> null
        }

    private fun heartbeat(value: Long): NativeAiEvent? =
        if (value <= Int.MAX_VALUE) NativeAiEvent.HeartbeatEcho(value.toInt()) else null

    internal companion object {
        private const val MAX_COMMAND = Int.MAX_VALUE.toLong()
        private const val MAGIC = 2
        private const val CTRL_FIELD = 3
        private const val HEARTBEAT_FIELD = 11

        /** Where the sub-messages of the AI data package live (open-g2-hub `even_ai.py`: fields 3..13). */
        val SUB_FIELDS: IntRange = 3..13
        private val events = mapOf(1L to NativeAiEvent.Scroll, 2L to NativeAiEvent.StreamComplete)

        /** Field 1 as the command id, or null when the frame does not start with it. */
        fun commandOf(fields: List<ProtoField>): Int? {
            val head = fields.firstOrNull()
            return if (head != null && head.isVarint(1) && head.value in 0L..MAX_COMMAND) head.value.toInt() else null
        }

        /** Field 2 (int32) as sent, 0 when absent (the proto3 default). */
        fun magicOf(fields: List<ProtoField>): Int = fields.lastOrNull { it.isVarint(MAGIC) }?.value?.toInt() ?: 0

        /**
         * The one sub-message the decoder reads for [command], picked by its field number (CTRL 3, HEARTBEAT 11, EVENT
         * the one length-delimited field in [SUB_FIELDS]); null when it is absent, not length-delimited or there twice.
         */
        fun subOf(
            command: Int,
            fields: List<ProtoField>,
        ): ProtoField? {
            val candidates =
                when (command) {
                    NativeAiCommand.CTRL -> fields.filter { it.number == CTRL_FIELD }
                    NativeAiCommand.HEARTBEAT -> fields.filter { it.number == HEARTBEAT_FIELD }
                    NativeAiCommand.EVENT -> fields.filter { it.number in SUB_FIELDS && it.bytes != null }
                    else -> emptyList()
                }
            return candidates.singleOrNull()?.takeIf { it.bytes != null }
        }

        /** Field 1 of a sub-message as a varint (0 when absent); other inner fields ignored, field 1 twice: null. */
        fun innerValue(inner: ByteArray): Long? {
            val ones = ProtoFields.read(inner)?.filter { it.number == 1 } ?: return null
            val only = ones.singleOrNull()
            return when {
                ones.isEmpty() -> 0L
                only != null && only.bytes == null && only.value >= 0 -> only.value
                else -> null
            }
        }
    }
}
