// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Save without a device (attachments UX step 13a): the bytes of the kept file go to the place he chose and to nothing
 * else; a place that cannot be opened or a write that breaks is a failed save; his own sent file is found again by its
 * name and size while the screen holds its picked uri.
 */
class AssistantSaveTest {
    @Test
    fun `a save writes exactly the bytes of the file to the place he chose`() {
        val bytes = ByteArray(300_000) { (it % 251).toByte() }
        val sink = ByteArrayOutputStream()
        assertTrue(copyBytes({ ByteArrayInputStream(bytes) }, { sink }))
        assertArrayEquals(bytes, sink.toByteArray())
        val empty = ByteArrayOutputStream()
        assertTrue(copyBytes({ ByteArrayInputStream(ByteArray(0)) }, { empty }), "an empty file saves too")
        assertEquals(0, empty.size())
    }

    @Test
    fun `a place that cannot be opened or a write that breaks is a failed save`() {
        assertFalse(copyBytes({ ByteArrayInputStream(byteArrayOf(1)) }, { null }), "no stream for the place")
        assertFalse(copyBytes({ ByteArrayInputStream(byteArrayOf(1)) }, { throw IOException("gone") }))
        assertFalse(copyBytes({ throw IOException("no file") }, { ByteArrayOutputStream() }), "the file cannot be read")
        val full =
            object : OutputStream() {
                override fun write(b: Int) = throw IOException("no space left")
            }
        assertFalse(copyBytes({ ByteArrayInputStream(ByteArray(10_000)) }, { full }))
        var closed = 0
        val tracked =
            object : InputStream() {
                override fun read(): Int = -1

                override fun close() {
                    closed++
                }
            }
        assertTrue(copyBytes({ tracked }, { ByteArrayOutputStream() }))
        assertEquals(1, closed, "the file is closed after the copy")
    }

    @Test
    fun `a sent file is found again by its name and size and another file is not`() {
        val picks = FilePicks()
        val photo = PendingFile("content://picker/1", "IMG_4021.jpg", 4_200_000, "image/jpeg")
        val report = PendingFile("content://picker/2", "report.pdf", null, "application/pdf")
        assertNull(picks.sourceOf("IMG_4021.jpg", 4_200_000))
        picks.remember(listOf(photo, report))
        assertEquals("content://picker/1", picks.sourceOf("IMG_4021.jpg", 4_200_000))
        assertEquals("content://picker/2", picks.sourceOf("report.pdf", null))
        assertNull(picks.sourceOf("IMG_4021.jpg", 4_200_001), "same name, other size: another file")
        assertNull(picks.sourceOf("other.pdf", null))
        picks.remember(listOf(PendingFile("content://picker/3", "report.pdf", null, "application/pdf")))
        assertEquals("content://picker/3", picks.sourceOf("report.pdf", null), "the newest pick of a name wins")
    }
}
