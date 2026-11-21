// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

/** The side a frame travels to: [S2D] reaches the phone, [D2S] leaves it. */
internal enum class Direction { S2D, D2S }

/** Why a frame was refused; [wire] is the name in the codec table of `protocol/README.md`. */
public enum class RefusalCode(
    public val wire: String,
) {
    FRAME_TOO_LARGE("frame_too_large"),
    FRAME_TOO_DEEP("frame_too_deep"),
    INVALID_TEXT("invalid_text"),
    INVALID_JSON("invalid_json"),
    INVALID_FRAME("invalid_frame"),
    INVALID_SEQ("invalid_seq"),
    FIELD_TOO_LONG("field_too_long"),
}

/** The outcome of the frame codec: the value, or the rule that refused the frame. No exception stands in for it. */
public sealed interface CodecResult<out T> {
    public data class Ok<out T>(
        public val value: T,
    ) : CodecResult<T>

    /** [path] names the field (`body.text`, `seq`, `frame`), never any of the input text. */
    public data class Refused(
        public val code: RefusalCode,
        public val path: String,
    ) : CodecResult<Nothing>
}

internal fun refused(
    code: RefusalCode,
    path: String,
): CodecResult.Refused = CodecResult.Refused(code, path)

internal inline fun <T, R> CodecResult<T>.andThen(next: (T) -> CodecResult<R>): CodecResult<R> =
    when (this) {
        is CodecResult.Ok -> next(value)
        is CodecResult.Refused -> this
    }
