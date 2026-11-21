// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/** Command ids of the AI data package field 1 (service `0x07`; catalogue 2026-11-13 section 1). */
public object NativeAiCommand {
    public const val CTRL: Int = 1
    public const val VAD_INFO: Int = 2
    public const val ASK: Int = 3
    public const val ANALYSE: Int = 4
    public const val REPLY: Int = 5
    public const val SKILL: Int = 6
    public const val PROMPT: Int = 7
    public const val EVENT: Int = 8
    public const val HEARTBEAT: Int = 9
    public const val CONFIG: Int = 10
}

/**
 * The firmware's built-in error screens of the native AI window (`PROMPT` type ids) that the gate lets through
 * (SEC-439: 1, 2, 3, 7, 8); the firmware also knows 4 TROUBLE_UNDERSTAND, 5 COMMAND_UNSUPPORT, 6 AUDIO_ERROR,
 * 9 COMMAND_EXE_FAIL, which stay denied.
 */
@Suppress("MagicNumber") // the numbers are the data of the table
public enum class NativeAiPrompt(
    public val id: Int,
) {
    NETWORK_ERR(1),
    BLE_DISCONNECT(2),
    SERVER_ERR(3),
    ASR_SERVER_ERR(7),
    AI_SERVER_ERR(8),
}

/**
 * Builders of the native AI window frames the phone sends (payloads of service [SERVICE]):
 * `{1 command, 2 magic, sub-message}`
 * with CTRL field 3 `{1 status}`, VAD_INFO field 4 `{1 2}` (speech ended), ASK field 5 `{1 cmdCnt 0, 2 streamEnable 0,
 * 4 text}` (his words so far, sent again on every partial), ANALYSE field 6 `{}`, REPLY field 7 `{1 0, 2 0, 4 chunk,
 * 6 fTextEnd 0}` per chunk and one `{1 0, 2 0, 4 "", 6 1}` at the end, PROMPT field 9 `{1 type}`, HEARTBEAT field 11
 * `{1 count}` (always written). These are the bytes of the working reference (T1.461 survey: unofficial local
 * assistant `dashboard.dart:80-161`, capture based; openCFW `even-ai.md:85-115`). Answer text goes in chunks of at
 * most [MAX_TEXT_BYTES] bytes cut between code points ([Utf8Chunks]). The caller gives every frame a fresh magic.
 * There is no builder for SKILL or CONFIG (the "Hey Even" switch stays as the vendor app left it). The PROMPT and
 * HEARTBEAT inner field number 1 is from the community schema.
 */
@Suppress("TooManyFunctions") // reason: one builder per frame of the one frame family (R19 RU-3), T1.461 VAD and REPLY
public object NativeAiFrames {
    public const val SERVICE: Int = 0x07
    public const val MAX_TEXT_BYTES: Int = 512
    public const val STATUS_WAKE_UP: Int = 1
    public const val STATUS_ENTER: Int = 2
    public const val STATUS_EXIT: Int = 3

    /** The VAD_INFO value the phone sends when his speech ended (VAD_END). */
    private const val VAD_END: Int = 2
    private const val CTRL_FIELD = 3
    private const val VAD_FIELD = 4
    private const val ASK_FIELD = 5
    private const val ANALYSE_FIELD = 6
    private const val REPLY_FIELD = 7
    private const val PROMPT_FIELD = 9
    private const val HEARTBEAT_FIELD = 11
    private const val CMD_CNT = 1
    private const val STREAM_ENABLE = 2
    private const val TEXT = 4
    private const val TEXT_END = 6

    public fun enter(magic: Int): ByteArray = ctrl(magic, STATUS_ENTER)

    public fun exit(magic: Int): ByteArray = ctrl(magic, STATUS_EXIT)

    /** VAD_INFO VAD_END `08 02 10 m 22 02 08 02`: his speech ended. */
    public fun vadEnd(magic: Int): ByteArray =
        frame(NativeAiCommand.VAD_INFO, magic, VAD_FIELD, ProtoWriter().varint(1, VAD_END.toLong()).bytes())

    public fun analyse(magic: Int): ByteArray = frame(NativeAiCommand.ANALYSE, magic, ANALYSE_FIELD, ByteArray(0))

    public fun heartbeat(
        magic: Int,
        count: Int,
    ): ByteArray {
        require(count >= 0) { "heartbeat count < 0" }
        return frame(NativeAiCommand.HEARTBEAT, magic, HEARTBEAT_FIELD, ProtoWriter().always(1, count.toLong()).bytes())
    }

    public fun prompt(
        magic: Int,
        prompt: NativeAiPrompt,
    ): ByteArray =
        frame(NativeAiCommand.PROMPT, magic, PROMPT_FIELD, ProtoWriter().varint(1, prompt.id.toLong()).bytes())

    /**
     * His words so far, the whole text each time (one frame; the text must not be empty): `08 03 10 m 2A L {08 00 10 00
     * 22 L text}`, no fTextEnd. A text longer than [MAX_TEXT_BYTES] gives its last bytes (cut at a code point): the
     * window shows the newest words, the agent still gets the whole text.
     */
    public fun ask(
        magic: Int,
        text: String,
    ): ByteArray {
        require(text.isNotEmpty()) { "empty text" }
        val inner = textHead().message(TEXT, Utf8Chunks.tail(text, MAX_TEXT_BYTES))
        return frame(NativeAiCommand.ASK, magic, ASK_FIELD, inner.bytes())
    }

    /** The answer as chunks of at most [MAX_TEXT_BYTES] bytes cut between code points; the text must not be empty. */
    public fun replyChunks(text: String): List<ByteArray> {
        require(text.isNotEmpty()) { "empty text" }
        return Utf8Chunks.split(text, MAX_TEXT_BYTES)
    }

    /** One answer chunk `08 05 10 m 3A L {08 00 10 00 22 L chunk 30 00}`; send them ~150 ms apart, then [replyEnd]. */
    public fun replyChunk(
        magic: Int,
        chunk: ByteArray,
    ): ByteArray {
        val inner = textHead().message(TEXT, chunk).always(TEXT_END, 0)
        return frame(NativeAiCommand.REPLY, magic, REPLY_FIELD, inner.bytes())
    }

    /** The end of the answer `08 05 10 m 3A 08 {08 00 10 00 22 00 30 01}` (empty text, fTextEnd 1). */
    public fun replyEnd(magic: Int): ByteArray {
        val inner = textHead().message(TEXT, ByteArray(0), keepEmpty = true).always(TEXT_END, 1)
        return frame(NativeAiCommand.REPLY, magic, REPLY_FIELD, inner.bytes())
    }

    private fun ctrl(
        magic: Int,
        status: Int,
    ): ByteArray = frame(NativeAiCommand.CTRL, magic, CTRL_FIELD, ProtoWriter().varint(1, status.toLong()).bytes())

    /** cmdCnt 0 and streamEnable 0, both written, as the reference sends them. */
    private fun textHead(): ProtoWriter = ProtoWriter().always(CMD_CNT, 0).always(STREAM_ENABLE, 0)

    private fun frame(
        command: Int,
        magic: Int,
        field: Int,
        inner: ByteArray,
    ): ByteArray =
        ProtoWriter()
            .always(1, command.toLong()) // field 1 always written, as the gate reads it
            .always(2, magic.toLong()) // field 2: int32, a negative magic takes 10 bytes
            .message(field, inner, keepEmpty = true)
            .bytes()
}
