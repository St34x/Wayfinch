// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/**
 * The in-app preview without a device (attachments UX step 14): the renderer is chosen by the
 * file's bytes, a text file is read up to 1 MB only, a huge image is sampled and fitted inside the screen, a PDF page
 * is fitted to the screen, and the preview's sources hold no web view, script, network or second Markdown renderer.
 */
class AssistantPreviewTest {
    private val pdf = "%PDF-1.7\n1 0 obj".toByteArray()
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D)
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10, 0x4A, 0x46)
    private val gif = "GIF89a....".toByteArray()
    private val webp = "RIFF\u0001\u0002\u0003\u0004WEBPVP8 ".toByteArray(Charsets.ISO_8859_1)

    private fun source(name: String) =
        File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages/$name").readText()

    private val previewFiles =
        listOf(
            "AssistantPreview.kt",
            "AssistantPreviewContent.kt",
            "AssistantPreviewRules.kt",
            "AssistantPdfPages.kt",
            "AssistantPdfColumn.kt",
        )

    @Test
    fun `an image a PDF a text and a Markdown file are told apart by their bytes`() {
        assertEquals(PreviewKind.PDF, previewKind(pdf, "report.pdf"))
        listOf(png, jpeg, gif, webp).forEach { assertEquals(PreviewKind.IMAGE, previewKind(it, "x")) }
        assertEquals(PreviewKind.TEXT, previewKind("plain words".toByteArray(), "notes.txt"))
        assertEquals(PreviewKind.TEXT, previewKind("{\"a\": 1}".toByteArray(), "data.json"))
        assertEquals(PreviewKind.MARKDOWN, previewKind("# Title".toByteArray(), "README.md"))
        assertEquals(PreviewKind.MARKDOWN, previewKind("# Title".toByteArray(), "Notes.MD"))
    }

    @Test
    fun `any other kind has no preview and the tap shows the menu`() {
        val zip = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0, 0, 0, 0)
        val mp4 = byteArrayOf(0, 0, 0, 0x18, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D)
        assertEquals(PreviewKind.NONE, previewKind(zip, "archive.zip"))
        assertEquals(PreviewKind.NONE, previewKind(mp4, "clip.mp4"))
        assertEquals(PreviewKind.NONE, previewKind(ByteArray(0), "empty.txt"), "a file of no bytes has nothing to show")
    }

    @Test
    fun `a name or a type that lies steers no bytes into the wrong renderer`() {
        assertEquals(PreviewKind.PDF, previewKind(pdf, "photo.png"), "PDF bytes named png are a PDF")
        assertEquals(PreviewKind.IMAGE, previewKind(png, "report.pdf"), "PNG bytes named pdf are an image")
        assertEquals(PreviewKind.NONE, previewKind(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0, 0), "notes.txt"))
        assertEquals(PreviewKind.TEXT, previewKind("<html><img src=x>".toByteArray(), "a.txt"), "literal text only")
    }

    @Test
    fun `a text file over the cap reads its first megabyte only and says it was cut`() {
        assertEquals(1_048_576, PreviewLimits.TEXT_BYTES, "the first 1 MB of the operator's order")
        val big = CountingStream(ByteArray(2 * PreviewLimits.TEXT_BYTES) { 'a'.code.toByte() })
        val head = checkNotNull(readTextHead(big, PreviewLimits.TEXT_BYTES))
        assertEquals(PreviewLimits.TEXT_BYTES, head.text.length)
        assertTrue(head.truncated)
        assertTrue(big.taken <= PreviewLimits.TEXT_BYTES + 1, "the cap and one byte of look-ahead were read, no more")
        val exact = readTextHead(ByteArrayInputStream(ByteArray(10) { 'b'.code.toByte() }), 10)
        assertFalse(checkNotNull(exact).truncated, "a file of exactly the cap is not cut")
        val small = checkNotNull(readTextHead(ByteArrayInputStream("hello".toByteArray()), PreviewLimits.TEXT_BYTES))
        assertEquals("hello", small.text)
        assertFalse(small.truncated)
    }

    @Test
    fun `a cut inside a character at the cap is dropped and the text stays valid`() {
        val bytes = "aé".repeat(4).toByteArray(Charsets.UTF_8) // 12 bytes: a, two-byte é, ...
        val head = checkNotNull(readTextHead(ByteArrayInputStream(bytes), 5))
        assertTrue(head.truncated)
        assertEquals("aéaé".take(head.text.length), head.text)
        assertFalse(head.text.contains('\uFFFD'))
    }

    @Test
    fun `text that is not UTF-8 or holds a NUL is no text`() {
        assertNull(readTextHead(ByteArrayInputStream(byteArrayOf(0x61, 0xC3.toByte(), 0x28)), 100), "bad UTF-8")
        assertNull(readTextHead(ByteArrayInputStream(byteArrayOf(0x61, 0, 0x62)), 100), "a NUL byte")
    }

    @Test
    fun `a huge image is sampled down and fitted inside the screen`() {
        val screenWidth = 1080
        val screenHeight = 2400
        val sample = sampleSizeFor(30_000, 30_000, screenWidth, screenHeight)
        assertTrue(sample >= 8 && sample and (sample - 1) == 0, "a power of two that shrinks it: $sample")
        val decodedWidth = 30_000 / sample
        val decodedHeight = 30_000 / sample
        assertTrue(decodedWidth.toLong() * decodedHeight * 4 <= 4L * screenWidth * screenHeight * 4, "decoded small")
        val (width, height) = fitBox(decodedWidth, decodedHeight, screenWidth, screenHeight)
        assertTrue(width <= screenWidth && height <= screenHeight, "$width x $height lies inside the screen")
        assertEquals(1, sampleSizeFor(800, 600, screenWidth, screenHeight), "a small image is decoded whole")
        assertEquals(listOf(800, 600), fitBox(800, 600, screenWidth, screenHeight).toList(), "and never enlarged")
    }

    @Test
    fun `a PDF page is drawn at the screen width and never larger than the screen`() {
        assertEquals(1080 to 1528, fitBox(595, 842, 1080, 2400, grow = true), "A4 at the screen's width")
        val (width, height) = fitBox(100, 5000, 1080, 2400, grow = true)
        assertTrue(width <= 1080 && height <= 2400, "a very tall page is fitted inside, not cut: $width x $height")
        assertEquals(1 to 1, fitBox(1, 1, 1, 1))
    }

    @Test
    fun `the preview sources hold no web view no script no network code and no Markdown renderer of their own`() {
        val banned =
            Regex(
                """WebView|JavaScript|evaluateJavascript|java\.net\.|HttpURLConnection|okhttp|URLConnection|""" +
                    """Markwon\.builder|usePlugin|Linkify|autoLink|fromHtml|MediaMetadataRetriever|ZipInputStream""",
            )
        previewFiles.forEach { assertFalse(banned.containsMatchIn(source(it)), "$it names a banned class") }
        assertTrue(banned.containsMatchIn("val v = WebView(context)"), "a planted web view passed")
        assertTrue(banned.containsMatchIn("evaluateJavascript(js, null)"), "a planted script passed")
        assertTrue(banned.containsMatchIn("java.net.URL(x).openStream()"), "a planted network call passed")
    }

    @Test
    fun `the Markdown preview calls the chat's one renderer and the decoders live only in the preview files`() {
        assertTrue(source("AssistantPreview.kt").contains("ChatMarkdown(context, style).show("))
        val decoders = Regex("""BitmapFactory|ImageDecoder|PdfRenderer""")
        val main = File(androidRoot, "app/src/main/kotlin")
        val users = main.walkTopDown().filter { it.isFile && decoders.containsMatchIn(it.readText()) }.map { it.name }
        assertEquals(setOf("AssistantPdfPages.kt", "AssistantPreviewContent.kt"), users.toSet())
    }

    @Test
    fun `a tap on a card opens its preview and a file with none opens the menu and his own card taps the same way`() {
        val agent = source("AssistantAgentFiles.kt")
        val keep = "preview.open(keptRequest(card.card.name, file), { menuAt(card, it) }, { more(card) })"
        assertTrue(agent.contains(keep))
        assertTrue(agent.contains("preview.open(request, { hisMenu(card, uri, it) }, { atDots() })"))
        assertTrue(source("AssistantFileChips.kt").contains("column.setOnClickListener { tap() }"))
        assertTrue(source("AssistantPage.kt").contains("agentFiles.hisTap(his)"))
    }

    @Test
    fun `his own picked file is opened for reading only`() {
        val picked = source("AssistantPreviewContent.kt").substringAfter("fun pickedRequest")
        assertTrue(picked.contains("openFileDescriptor(uri, \"r\")"), "the handle is read only")
        assertFalse(picked.contains("openOutputStream"), "nothing is written to his file")
        assertFalse(picked.contains("\"w"), "no write mode")
        assertFalse(picked.contains("takePersistableUriPermission"), "no grant is kept")
    }

    @Test
    fun `the cut line is a string resource and the preview reads it from there`() {
        val strings = File(androidRoot, "app/src/main/res/values/strings_assistant.xml").readText()
        val line = "<string name=\"app_assistant_preview_truncated\">Showing the first 1 MB.</string>"
        assertTrue(strings.contains(line))
        assertTrue(source("AssistantPreview.kt").contains("R.string.app_assistant_preview_truncated"))
    }

    /** A stream that counts the bytes taken from it. */
    private class CountingStream(
        private val bytes: ByteArray,
    ) : InputStream() {
        var taken = 0
            private set
        private var at = 0

        override fun read(): Int = if (at < bytes.size) bytes[at++].toInt().and(0xFF).also { taken++ } else -1

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (at >= bytes.size) return -1
            val count = minOf(length, bytes.size - at)
            System.arraycopy(bytes, at, buffer, offset, count)
            at += count
            taken += count
            return count
        }
    }
}
