// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The platform `PdfRenderer` over one PDF the phone holds (attachments UX step 14a), the only PDF code of the app:
 * every call to the renderer runs on its own single thread (the renderer is not thread safe), never on the main
 * thread; a page is drawn at the screen's width and never larger than [maxWidth] x [maxHeight] pixels, so a page costs
 * one screen-sized bitmap and the file is never rendered whole. Opening throws when the file is not a readable PDF
 * (corrupt, password protected); the caller then shows the menu instead. [close] frees the renderer and its handle.
 */
internal class AssistantPdfPages(
    private val file: ParcelFileDescriptor,
    private val maxWidth: Int,
    private val maxHeight: Int,
) : AutoCloseable {
    private val renderer = PdfRenderer(file)
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "pdf-pages") }
    private val main = Handler(Looper.getMainLooper())

    /** The pages the file holds. */
    val count: Int get() = renderer.pageCount

    /** Page [index] on a white sheet at the screen's width, inside the screen; blocking, off the main thread. */
    fun page(index: Int): Bitmap =
        renderer.openPage(index).use { page ->
            val (width, height) = fitBox(page.width, page.height, maxWidth, maxHeight, grow = true)
            val sheet = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            sheet.eraseColor(Color.WHITE) // ui-literal-ok: the renderer draws dark ink for a white sheet of paper
            page.render(sheet, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            sheet
        }

    /** Draws page [index] on the render thread; [done] gets the bitmap (null: it failed) on the main thread. */
    fun render(
        index: Int,
        done: (Bitmap?) -> Unit,
    ) {
        worker.execute {
            val sheet = runCatching { page(index) }.getOrNull()
            main.post { done(sheet) }
        }
    }

    override fun close() {
        worker.execute {
            runCatching { renderer.close() }
            runCatching { file.close() }
        }
        worker.shutdown()
    }
}
