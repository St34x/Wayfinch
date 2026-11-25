// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Size
import java.io.File
import java.io.IOException

/** The preview request of the kept [file]: its bytes read only, its handle read only. */
internal fun keptRequest(
    name: String,
    file: File,
): PreviewRequest =
    PreviewRequest(
        name,
        { file.inputStream() },
        { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) },
    )

/** The preview request of the file he picked at [uri]: opened read only (mode `r`), never written (UX step 18b). */
internal fun pickedRequest(
    context: Context,
    name: String,
    uri: Uri,
): PreviewRequest =
    PreviewRequest(
        name,
        { context.contentResolver.openInputStream(uri) ?: throw IOException("no stream") },
        { context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("no handle") },
    )

/** What a file became before the preview opens: its [kind] with the [bitmap], the [text] or the [pdf] pages. */
internal class Prepared(
    val kind: PreviewKind,
    val bitmap: Bitmap? = null,
    val text: TextHead? = null,
    val pdf: AssistantPdfPages? = null,
)

/**
 * Reads and decodes [request] for the preview (blocking: off the main thread), choosing the renderer by the file's
 * first bytes. Null when no preview can open: another kind, a corrupt or password-protected PDF, an image that does not
 * decode, text that is not UTF-8 or holds a NUL; the tap then opens the menu (UX Q8). Images come out inside [screen],
 * a PDF is opened and its first page drawn once to prove it readable, text is at most [PreviewLimits.TEXT_BYTES].
 */
internal fun preparePreview(
    request: PreviewRequest,
    screen: Size,
): Prepared? {
    val head = request.stream().use { it.readNBytes(PREVIEW_HEAD_BYTES) }
    return when (val kind = previewKind(head, request.name)) {
        PreviewKind.IMAGE -> decodeImage(request, screen)?.let { Prepared(kind, bitmap = it) }
        PreviewKind.PDF -> openPdf(request, screen)?.let { Prepared(kind, pdf = it) }
        PreviewKind.TEXT, PreviewKind.MARKDOWN -> textHead(request)?.let { Prepared(kind, text = it) }
        PreviewKind.NONE -> null
    }
}

/** The first [PreviewLimits.TEXT_BYTES] of [request] as text, or null when they are not text. */
private fun textHead(request: PreviewRequest): TextHead? =
    request.stream().use { readTextHead(it, PreviewLimits.TEXT_BYTES) }

/** The image decoded downsampled (never at full size) and fitted inside [screen]; null when it does not decode. */
internal fun decodeImage(
    request: PreviewRequest,
    screen: Size,
): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    request.stream().use { BitmapFactory.decodeStream(it, null, bounds) }
    val readable = bounds.outWidth > 0 && bounds.outHeight > 0
    return if (readable) sampled(request, bounds, screen)?.let { fitted(it, screen) } else null
}

/** The image of [request] decoded at a power-of-two sample of [bounds] (about the screen's size or twice it). */
private fun sampled(
    request: PreviewRequest,
    bounds: BitmapFactory.Options,
    screen: Size,
): Bitmap? {
    val options = BitmapFactory.Options()
    options.inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, screen.width, screen.height)
    return request.stream().use { BitmapFactory.decodeStream(it, null, options) }
}

/** [decoded] scaled down to lie inside [screen] (itself when it already does); the larger copy is given back. */
private fun fitted(
    decoded: Bitmap,
    screen: Size,
): Bitmap {
    val (width, height) = fitBox(decoded.width, decoded.height, screen.width, screen.height)
    if (width == decoded.width && height == decoded.height) return decoded
    return Bitmap.createScaledBitmap(decoded, width, height, true).also { if (it !== decoded) decoded.recycle() }
}

/**
 * The PDF opened for the preview, or null when it is not a readable PDF with a first page; nothing stays open then (a
 * corrupt or password-protected file throws from the renderer's open and its handle is closed here).
 */
internal fun openPdf(
    request: PreviewRequest,
    screen: Size,
): AssistantPdfPages? {
    val descriptor = runCatching { request.descriptor() }.getOrNull() ?: return null
    val pages = runCatching { AssistantPdfPages(descriptor, screen.width, screen.height) }.getOrNull()
    val first = pages?.let { runCatching { if (it.count > 0) it.page(0) else null }.getOrNull() }
    first?.recycle()
    when {
        pages == null -> runCatching { descriptor.close() }
        first == null -> pages.close()
    }
    return pages.takeIf { first != null }
}
