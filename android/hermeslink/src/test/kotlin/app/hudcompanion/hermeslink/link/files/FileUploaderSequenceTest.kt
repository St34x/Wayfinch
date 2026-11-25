// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.files

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.util.concurrent.TimeUnit

/** Several files of one message: one after the other, a failure stops the list, Retry sends only what is missing. */
class FileUploaderSequenceTest {
    private val server = MockWebServer().apply { start() }

    @AfterEach
    fun stop() = server.shutdown()

    private val uploader: FileUploader
        get() {
            val link =
                Request
                    .Builder()
                    .url(server.url("/ws"))
                    .header("Authorization", "Bearer plantedvalue")
                    .build()
            return FileUploader(OkHttpClient(), link, UploadSettings()) {}
        }

    private fun files(count: Int) =
        List(count) { i ->
            val bytes = "plant$i".toByteArray()
            OutgoingFile(UploadSource("f$i.bin", null, bytes.size.toLong()) { ByteArrayInputStream(bytes) })
        }

    private fun stored(i: Int) = MockResponse().setResponseCode(CREATED).setBody("{\"fileId\":\"${fileId(i)}\"}")

    private fun fileId(i: Int) = "01JDZQ7A1B2C3D4E5F6G7H8J0" + CROCKFORD[i]

    @Test
    fun `thirty-two files go one after the other and each gets its own fileId`() {
        val list = files(MOST)
        repeat(MOST) { server.enqueue(stored(it)) }
        assertNull(uploader.uploadAll(list) { _, _ -> })
        assertEquals(List(MOST) { fileId(it) }, list.map { it.fileId })
        val sent = List(MOST) { server.takeRequest(WAIT_S, TimeUnit.SECONDS)?.getHeader("X-Upload-Id") }
        assertEquals(list.map { it.uploadId }, sent, "in pick order, one request per file")
        assertEquals(MOST, list.map { it.uploadId }.toSet().size, "an upload id per pick")
    }

    @Test
    fun `a failure stops the list and Retry sends only the missing files with their own upload ids`() {
        val list = files(TWELVE)
        repeat(FIRST_PART) { server.enqueue(stored(it)) }
        server.enqueue(MockResponse().setResponseCode(FULL))
        assertEquals(UploadFailure.SERVER_FULL, uploader.uploadAll(list) { _, _ -> })
        assertEquals(FIRST_PART + 1, server.requestCount, "the files after the failed one are not tried")
        repeat(FIRST_PART + 1) { server.takeRequest(WAIT_S, TimeUnit.SECONDS) }
        (FIRST_PART until TWELVE).forEach { server.enqueue(stored(it)) }
        assertNull(uploader.uploadAll(list) { _, _ -> })
        val again = List(TWELVE - FIRST_PART) { server.takeRequest(WAIT_S, TimeUnit.SECONDS)?.getHeader("X-Upload-Id") }
        assertEquals(list.drop(FIRST_PART).map { it.uploadId }, again, "the failed file again with the same id")
        assertEquals(List(TWELVE) { fileId(it) }, list.map { it.fileId })
    }

    @Test
    fun `progress names the file by its place in the list`() {
        val list = files(2)
        repeat(2) { server.enqueue(stored(it)) }
        val seen = mutableListOf<Int>()
        assertNull(uploader.uploadAll(list) { index, _ -> seen += index })
        assertEquals(listOf(0, 1), seen.distinct())
    }

    private companion object {
        private const val CREATED = 201
        private const val FULL = 507
        private const val MOST = 32
        private const val TWELVE = 12
        private const val FIRST_PART = 5
        private const val CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        private const val WAIT_S = 5L
    }
}
