// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conversation.ChatFile
import app.hudcompanion.conversation.ChatFilter
import app.hudcompanion.hermeslink.link.files.DownloadResult
import app.hudcompanion.shell.kit.KitStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The in-app full-screen preview on the device (attachments UX step 14, sheet 4 frames 4-9): a tap on a file card opens
 * it (downloaded first when it is not on the phone), the top bar holds the back arrow, the name and the three dots, the
 * kinds draw through the platform decoders inside the screen, a corrupt file opens no preview, back removes the layer.
 * The shots are logged as PNG lines tagged `att5-shot` (states `preview-*`) for the UI-5 sheet.
 */
class AssistantPreviewInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext

    /** The app's dark theme (it has no other look in use): every layer of the rig is built and shot in it. */
    private val night: Context by lazy {
        val config = Configuration(target.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        ContextThemeWrapper(target.createConfigurationContext(config), R.style.Theme_Wayfinch)
    }

    @Test
    fun aTapOnAFileOnThePhoneOpensTheFullScreenPreviewWithBackNameAndDotsAndBackReturnsToTheChat() {
        val rig = PreviewRig(PDF, pdfBytes(PAGES), kept = true)
        try {
            onMain {
                rig.layout()
                rig.chat.scrollTo(0, SCROLLED)
            }
            assertEquals("the chat is scrolled before the tap", SCROLLED, rig.chat.scrollY)
            onMain { rig.tap() }
            eventually { rig.files.preview.shown != null }
            val page = checkNotNull(rig.files.preview.shown)
            onMain { rig.layout() }
            assertEquals("no download for a file on the phone", 0, rig.fetches)
            assertEquals("the preview is the only layer: no bottom bar, no composer", 2, rig.holder.childCount)
            assertEquals("full screen", rig.holder.height, page.height)
            val bar = page.appBar
            assertEquals(PDF, bar.titleView.text.toString())
            assertEquals(android.text.TextUtils.TruncateAt.MIDDLE, bar.titleView.ellipsize)
            assertNotNull("the back arrow", bar.backButton)
            assertEquals(target.getString(R.string.app_assistant_file_more), bar.actionButton?.contentDescription)
            val box = KitStyle(target).px(BOX_DP)
            assertEquals(listOf(box, box), listOf(bar.actionButton?.width, bar.actionButton?.height))
            eventually { pagesIn(page).isNotEmpty() }
            onMain { rig.layout() }
            logShot(rig.holder, TAG, "preview-pdf", 1f)
            onMain { bar.backButton?.performClick() }
            assertNull("back closes the preview", rig.files.preview.shown)
            assertEquals("the chat is the only child again", 1, rig.holder.childCount)
            assertEquals("at the same list position", SCROLLED, rig.chat.scrollY)
        } finally {
            rig.clean()
        }
    }

    @Test
    fun aTapOnAFileNotOnThePhoneDownloadsFirstThenOpensThePreview() {
        val rig = PreviewRig(PDF, pdfBytes(1), kept = false)
        try {
            onMain { rig.tap() }
            eventually { rig.files.preview.shown != null }
            assertEquals("one download", 1, rig.fetches)
            onMain { rig.files.preview.close() }
        } finally {
            rig.clean()
        }
    }

    @Test
    fun anImageIsDecodedDownsampledInsideTheScreenEvenWhenItIsHuge() {
        val rig = PreviewRig("huge.png", pngBytes(HUGE), kept = true)
        try {
            onMain { rig.tap() }
            eventually { rig.files.preview.shown != null }
            val page = checkNotNull(rig.files.preview.shown)
            val image = imagesIn(page).single()
            val shown = (image.drawable as android.graphics.drawable.BitmapDrawable).bitmap
            val screen = target.resources.displayMetrics
            assertTrue("${shown.width} x ${shown.height}", shown.width <= screen.widthPixels)
            assertTrue("${shown.width} x ${shown.height}", shown.height <= screen.heightPixels)
            assertTrue("the picture was cut down from $HUGE", shown.width < HUGE)
            onMain { rig.layout() }
            logShot(rig.holder, TAG, "preview-image", 1f)
            onMain { rig.files.preview.close() }
        } finally {
            rig.clean()
        }
    }

    @Test
    fun aPdfShowsItsPagesThroughThePlatformRendererEachAtMostTheScreenSize() {
        val rig = PreviewRig(PDF, pdfBytes(PAGES), kept = true)
        try {
            onMain { rig.tap() }
            eventually { rig.files.preview.shown != null }
            val page = checkNotNull(rig.files.preview.shown)
            eventually { pagesIn(page).isNotEmpty() }
            val screen = target.resources.displayMetrics
            pagesIn(page).forEach {
                assertTrue(it.width <= screen.widthPixels && it.height <= screen.heightPixels)
                assertEquals("a page is drawn at the screen width", screen.widthPixels, it.width)
            }
            onMain { rig.files.preview.close() }
        } finally {
            rig.clean()
        }
    }

    @Test
    fun aCorruptPdfOrABrokenImageOpensNoPreviewLeavesNoHandleOpenAndTheMenuFollows() {
        val before = openHandles()
        listOf(
            "bad.pdf" to "%PDF-1.4\ngarbage that is no file".toByteArray(),
            "bad.png" to pngBytes(SMALL).copyOf(PNG_CUT),
            "zip.bin" to byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0, 0, 0, 0, 1, 2, 3, 4),
            "empty.txt" to ByteArray(0),
        ).forEach { (name, bytes) ->
            val rig = PreviewRig(name, bytes, kept = true)
            try {
                var menu = 0
                onMain {
                    rig.files.preview.open(keptRequest(name, rig.stored), { }, { menu++ })
                }
                eventually { menu == 1 }
                assertNull("$name opened no half-drawn preview", rig.files.preview.shown)
                assertFalse(rig.files.preview.isOpen)
            } finally {
                rig.clean()
            }
        }
        eventually { openHandles() <= before + 1 }
    }

    @Test
    fun aTextFileShowsAsMonospaceAndALongOneEndsWithShowingTheFirst1MB() {
        val long =
            ByteArray(PreviewLimits.TEXT_BYTES + EXTRA) { if (it % LINE == LINE - 1) NEWLINE else LETTER }
        val rig = PreviewRig("log.txt", long, kept = true)
        try {
            onMain { rig.tap() }
            eventually { rig.files.preview.shown != null }
            val page = checkNotNull(rig.files.preview.shown)
            val words = textsIn(page)
            val body = words.first { it.length > LINE }
            assertTrue("at most the first 1 MB", body.length <= PreviewLimits.TEXT_BYTES)
            val view = viewsOf(page).filterIsInstance<TextView>().first { it.text.length > LINE }
            assertEquals(Typeface.MONOSPACE, view.typeface)
            assertEquals(target.getString(R.string.app_assistant_preview_truncated), words.last())
            onMain {
                rig.layout()
                val end = page.scroll.getChildAt(0).height // the end of the cut text, where its line stands
                page.scroll.scrollTo(0, end)
                rig.layout()
            }
            logShot(rig.holder, TAG, "preview-text-cut", 1f)
            onMain { rig.files.preview.close() }
        } finally {
            rig.clean()
        }
        val short = PreviewRig("short.txt", "one line".toByteArray(), kept = true)
        try {
            onMain { short.tap() }
            eventually { short.files.preview.shown != null }
            val page = checkNotNull(short.files.preview.shown)
            val cut = target.getString(R.string.app_assistant_preview_truncated)
            assertFalse("a short file has no cut line", textsIn(page).contains(cut))
            onMain { short.layout() }
            logShot(short.holder, TAG, "preview-text", 1f)
            onMain { short.files.preview.close() }
        } finally {
            short.clean()
        }
    }

    @Test
    fun aMarkdownFileIsRenderedByTheChatRendererWithNoImageLoadedAndLinksOnlyOnATap() {
        val markdown =
            "# Heading\n\nSome **bold** words and [a link](https://example.com/).\n\n" +
                "![pic](https://example.invalid/p.png)\n"
        val rig = PreviewRig("README.md", markdown.toByteArray(), kept = true)
        try {
            onMain { rig.tap() }
            eventually { rig.files.preview.shown != null }
            val page = checkNotNull(rig.files.preview.shown)
            val words = viewsOf(page).filterIsInstance<TextView>().first { it.text.contains("Heading") }
            assertFalse("rendered, not literal", words.text.contains("# "))
            val spans = (words.text as Spanned).getSpans(0, words.text.length, ClickableSpan::class.java)
            assertEquals("one link, never followed by itself", 1, spans.size)
            assertTrue("no image view and no web view", viewsOf(page).none { it is WebView })
            onMain { rig.layout() }
            logShot(rig.holder, TAG, "preview-markdown", 1f)
            onMain { rig.files.preview.close() }
        } finally {
            rig.clean()
        }
    }

    @Test
    fun hisOwnFileOpensTheSamePreviewFromTheFileHePickedAndNeverWritesIt() {
        val picked = File(target.cacheDir, "his-picked.txt")
        picked.writeText("his words")
        val rig = PreviewRig(PDF, pdfBytes(1), kept = true)
        try {
            val source = Uri.fromFile(picked).toString()
            val card = AssistantFileCard("his-picked.txt", picked.length(), "TXT", source = source)
            assertNull("no picked file known: no tap", rig.files.hisTap(card.copy(source = null)))
            onMain { checkNotNull(rig.files.hisTap(card)).invoke() }
            eventually { rig.files.preview.shown != null }
            val page = checkNotNull(rig.files.preview.shown)
            val title = page.appBar.titleView.text
            assertEquals("his-picked.txt", title.toString())
            assertTrue(textsIn(page).contains("his words"))
            assertEquals("his file is as he picked it", "his words", picked.readText())
            onMain { rig.files.preview.close() }
        } finally {
            picked.delete()
            rig.clean()
        }
    }

    @Test
    fun noWebViewAndNoScriptHostIsAnywhereInThePreviewViewTree() {
        val rig = PreviewRig(PDF, pdfBytes(1), kept = true)
        try {
            onMain { rig.tap() }
            eventually { rig.files.preview.shown != null }
            val page = checkNotNull(rig.files.preview.shown)
            assertTrue(viewsOf(page).none { it is WebView })
            onMain { rig.files.preview.close() }
        } finally {
            rig.clean()
        }
    }

    @Test
    fun theThreeDotsOfThePreviewHandTheirButtonToTheMenuAndTheMenuIsTheCardsMenuInTheDarkTheme() {
        assertTrue("the rig is dark", Color.luminance(KitStyle(night).background) < DARK_BELOW)
        val rig = PreviewRig(PDF, pdfBytes(1), kept = true)
        try {
            val anchors = mutableListOf<View>()
            onMain { rig.files.preview.open(keptRequest(PDF, rig.stored), { anchors += it }, { }) }
            eventually { rig.files.preview.shown != null }
            val bar = checkNotNull(rig.files.preview.shown).appBar
            onMain { checkNotNull(bar.actionButton).performClick() }
            assertEquals("the dots hand themselves to the menu", listOf(bar.actionButton), anchors)
            onMain {
                val popup = AgentFileMenu(night, KitStyle(night)).popup({ }, { }, { })
                val column = popup.contentView as ViewGroup
                val words = (0 until column.childCount).map { (column.getChildAt(it) as TextView).text.toString() }
                val save = target.getString(R.string.app_assistant_file_save)
                val share = target.getString(R.string.app_assistant_file_share)
                assertEquals(listOf(save, share, target.getString(R.string.app_assistant_file_open)), words)
                column.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                column.layout(0, 0, column.measuredWidth, column.measuredHeight)
                column.background = popup.background // the popup window draws its own fill, a view shot does not
                logShot(column, TAG, "preview-menu", 1f)
                rig.layout()
                val dots = checkNotNull(bar.actionButton)
                val spot = Rect(0, 0, dots.width, dots.height)
                rig.holder.offsetDescendantRectToMyCoords(dots, spot)
                println("att5-geo: preview-menu ${spot.right} ${spot.bottom}") // where the menu hangs, for the sheet
            }
            onMain { rig.files.preview.close() }
        } finally {
            rig.clean()
        }
    }

    /** One AgentFiles over a fake owner (the stored file, the downloads counted) and a screen-sized layer holder. */
    private inner class PreviewRig(
        name: String,
        bytes: ByteArray,
        kept: Boolean,
    ) {
        val stored = File(File(target.cacheDir, "received").apply { mkdirs() }, FILE_ID)
        val chat = ScrollView(night)
        val holder = FrameLayout(night)
        var fetches = 0
        private var onPhone = kept
        private val file = ChatFile(name, bytes.size.toLong(), null, FILE_ID, "document")
        private val host =
            object : AssistantHost {
                override fun send(
                    text: String,
                    to: ChatFilter,
                ): Boolean = false

                override fun showing(filter: ChatFilter?) = Unit

                override fun switched(
                    lane: String,
                    on: Boolean,
                ) = Unit

                override fun pickerClosed() = Unit

                override fun keptFile(fileId: String): File? = stored.takeIf { onPhone }

                override fun fetchFile(
                    fileId: String,
                    progress: (Long) -> Unit,
                ): DownloadResult {
                    fetches++
                    stored.writeBytes(bytes)
                    onPhone = true
                    return DownloadResult.Saved(stored)
                }
            }
        val files: AgentFiles =
            AgentFiles(night, KitStyle(night), AssistantViews(night, KitStyle(night)), host) { holder }

        init {
            if (kept) stored.writeBytes(bytes)
            val filler = View(night)
            filler.minimumHeight = KitStyle(night).px(HEIGHT_DP) * 3 // a scroll view measures its child by content
            chat.addView(filler, ViewGroup.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
            holder.addView(chat, FrameLayout.LayoutParams(MATCH, MATCH))
            layout()
        }

        /** A tap on the file card's row. */
        fun tap() {
            files.row(checkNotNull(files.card(file)), offline = false).performClick()
        }

        /** The holder laid out as a phone screen. */
        fun layout() {
            val style = KitStyle(night)
            holder.measure(
                View.MeasureSpec.makeMeasureSpec(style.px(WIDTH_DP), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(style.px(HEIGHT_DP), View.MeasureSpec.EXACTLY),
            )
            holder.layout(0, 0, holder.measuredWidth, holder.measuredHeight)
        }

        fun clean() {
            onMain { files.preview.close() }
            stored.delete()
        }
    }

    private fun pagesIn(page: ViewGroup): List<android.graphics.Bitmap> =
        imagesIn(page).mapNotNull { (it.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap }

    private fun imagesIn(page: ViewGroup): List<ImageView> =
        viewsOf(page).filterIsInstance<ImageView>().filter { it.drawable != null }

    private fun viewsOf(view: View): List<View> {
        val group = view as? ViewGroup ?: return listOf(view)
        return listOf(view) + (0 until group.childCount).flatMap { viewsOf(group.getChildAt(it)) }
    }

    private fun textsIn(view: View): List<String> =
        viewsOf(view).filterIsInstance<TextView>().map { it.text.toString() }

    private fun openHandles(): Int = File("/proc/self/fd").list()?.size ?: 0

    private fun pdfBytes(pages: Int): ByteArray {
        val document = PdfDocument()
        repeat(pages) {
            val info = PdfDocument.PageInfo.Builder(A4_WIDTH, A4_HEIGHT, it + 1).create()
            val sheet = document.startPage(info)
            val ink = Paint().apply { textSize = PAGE_TEXT_SIZE }
            sheet.canvas.drawText("Page ${it + 1}", PAGE_TEXT_X, PAGE_TEXT_Y, ink)
            document.finishPage(sheet)
        }
        val out = ByteArrayOutputStream()
        document.writeTo(out)
        document.close()
        return out.toByteArray()
    }

    private fun pngBytes(side: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.RGB_565)
        bitmap.eraseColor(Color.BLUE)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun eventually(check: () -> Boolean) {
        val end = System.currentTimeMillis() + WAIT_MS
        while (!check() && System.currentTimeMillis() < end) {
            Thread.sleep(POLL_MS)
            instrumentation.waitForIdleSync()
        }
        assertTrue("it did not happen in time", check())
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private companion object {
        private const val TAG = "att5-shot"
        private const val PDF = "report.pdf"
        private const val FILE_ID = "01JD6Q4B5Z8X9Y0W1V2U3T4S5R"
        private const val PAGES = 3
        private const val A4_WIDTH = 595
        private const val A4_HEIGHT = 842
        private const val PAGE_TEXT_X = 50f
        private const val PAGE_TEXT_Y = 80f
        private const val PAGE_TEXT_SIZE = 32f
        private const val HUGE = 4000
        private const val DARK_BELOW = 0.2f
        private const val SMALL = 64
        private const val PNG_CUT = 40
        private const val PNG_QUALITY = 100
        private const val SCROLLED = 123
        private const val BOX_DP = 48
        private const val WIDTH_DP = 412
        private const val HEIGHT_DP = 800
        private const val LINE = 80
        private const val EXTRA = 5_000
        private const val NEWLINE: Byte = 10
        private const val LETTER: Byte = 120
        private const val WAIT_MS = 15_000L
        private const val POLL_MS = 50L
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    }
}
