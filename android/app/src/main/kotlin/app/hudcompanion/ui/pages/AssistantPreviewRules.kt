// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.os.ParcelFileDescriptor
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import kotlin.math.roundToInt

/** What the in-app preview of a file shows it as (UX step 14); [NONE]: no preview, the tap opens the menu. */
internal enum class PreviewKind { IMAGE, PDF, TEXT, MARKDOWN, NONE }

/** The most bytes of a text or Markdown file the preview reads (UX step 14: the first 1 MB, a rendering bound). */
internal object PreviewLimits {
    const val TEXT_BYTES: Int = 1_048_576
}

/**
 * One file to preview: its shown [name], [stream] opens its bytes afresh (read only) and [descriptor] opens a seekable
 * read-only handle for the PDF renderer; either may throw when the phone can no longer read the file.
 */
internal class PreviewRequest(
    val name: String,
    val stream: () -> InputStream,
    val descriptor: () -> ParcelFileDescriptor,
)

/** The first bytes of a text file: the shown [text] and whether the file went on past the cap ([truncated]). */
internal class TextHead(
    val text: String,
    val truncated: Boolean,
)

private val PNG = "\u0089PNG".toByteArray(Charsets.ISO_8859_1)
private val JPEG = "\u00FF\u00D8\u00FF".toByteArray(Charsets.ISO_8859_1)
private val GIF = "GIF8".toByteArray(Charsets.US_ASCII)
private val RIFF = "RIFF".toByteArray(Charsets.US_ASCII)
private val WEBP = "WEBP".toByteArray(Charsets.US_ASCII)
private val PDF_MAGIC = "%PDF-".toByteArray(Charsets.US_ASCII)
private const val WEBP_AT = 8
private const val SNIFF_BYTES = 12

/** How many bytes of a file [previewKind] needs to see. */
internal const val PREVIEW_HEAD_BYTES: Int = SNIFF_BYTES

private fun ByteArray.starts(
    prefix: ByteArray,
    at: Int = 0,
): Boolean = size >= at + prefix.size && prefix.indices.all { this[at + it] == prefix[it] }

/**
 * The kind the bytes in [head] (the file's first bytes) make, never the name or the MIME (a lying name steers
 * nothing): `%PDF-` is a PDF, the signature of PNG, JPEG, GIF or WebP an image; any other file whose first bytes hold
 * no NUL is text, Markdown when [name] ends `.md`. [PreviewKind.NONE] for the rest; the caller still decodes, and a
 * file that does not decode is no preview either.
 */
internal fun previewKind(
    head: ByteArray,
    name: String,
): PreviewKind =
    when {
        head.starts(PDF_MAGIC) -> PreviewKind.PDF
        isImage(head) -> PreviewKind.IMAGE
        head.isEmpty() || head.any { it == 0.toByte() } -> PreviewKind.NONE
        name.lowercase(Locale.ROOT).endsWith(".md") -> PreviewKind.MARKDOWN
        else -> PreviewKind.TEXT
    }

/** The signature of a PNG, JPEG, GIF or WebP file at the start of [head]. */
private fun isImage(head: ByteArray): Boolean =
    head.starts(PNG) || head.starts(JPEG) || head.starts(GIF) || (head.starts(RIFF) && head.starts(WEBP, WEBP_AT))

/**
 * Reads at most [max] bytes of [stream] and decodes them as strict UTF-8 (a cut inside a character at the cap is
 * dropped, not an error); null when the bytes hold a NUL or are not UTF-8, so a binary file is no text.
 */
internal fun readTextHead(
    stream: InputStream,
    max: Int,
): TextHead? {
    val bytes = ByteArray(max)
    var filled = 0
    while (filled < max) {
        val read = stream.read(bytes, filled, max - filled)
        if (read < 0) break
        filled += read
    }
    val truncated = filled == max && stream.read() >= 0
    val hasNul = (0 until filled).any { bytes[it] == 0.toByte() }
    return if (hasNul) null else decodeUtf8(bytes, filled, truncated)
}

/** The first [length] [bytes] as strict UTF-8, or null when they are not; [truncated]: a cut last character is left. */
private fun decodeUtf8(
    bytes: ByteArray,
    length: Int,
    truncated: Boolean,
): TextHead? {
    val decoder =
        Charsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
    val out = CharBuffer.allocate(length)
    val result = decoder.decode(ByteBuffer.wrap(bytes, 0, length), out, !truncated)
    out.flip()
    return if (result.isError) null else TextHead(out.toString(), truncated)
}

/**
 * The size of [width] x [height] pixels shrunk (never grown) to lie inside [maxWidth] x [maxHeight], aspect kept, at
 * least 1 x 1; with [grow] the width is brought to [maxWidth] first (a PDF page drawn at the screen's width) and the
 * result still lies inside the box.
 */
@Suppress("LongParameterList") // reason: the box (four numbers) and the grow switch are one rule
internal fun fitBox(
    width: Int,
    height: Int,
    maxWidth: Int,
    maxHeight: Int,
    grow: Boolean = false,
): Pair<Int, Int> {
    val scaleWidth = maxWidth.toDouble() / width
    val scaleHeight = maxHeight.toDouble() / height
    val scale = minOf(scaleWidth, scaleHeight).let { if (grow) it else minOf(it, 1.0) }
    return (width * scale).roundToInt().coerceIn(1, maxWidth) to (height * scale).roundToInt().coerceIn(1, maxHeight)
}

/**
 * The power-of-two `inSampleSize` that decodes a [width] x [height] image to at most twice [maxWidth] x [maxHeight]
 * (the exact fit follows by [fitBox]); 1 when it already fits. A huge picture is never decoded at full size.
 */
internal fun sampleSizeFor(
    width: Int,
    height: Int,
    maxWidth: Int,
    maxHeight: Int,
): Int {
    var sample = 1
    while (width / (sample * 2) >= maxWidth || height / (sample * 2) >= maxHeight) sample *= 2
    return sample
}
