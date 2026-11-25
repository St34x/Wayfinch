// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.files

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * One `GET /files/<fileId>` over the downloader against a fake `/files` server on plain HTTP (the link's TLS parts have
 * their own tests): where the bytes land, what the request carries, and what each answer leaves on disk.
 */
class FileDownloaderTest {
    private val server = MockWebServer().apply { start() }

    private val root: File = Files.createTempDirectory("received-test").toFile()

    @AfterEach
    fun stop() {
        server.shutdown()
        root.deleteRecursively()
    }

    private fun downloader(): Pair<FileDownloader, ReceivedFiles> {
        val link =
            Request
                .Builder()
                .url(server.url("/ws"))
                .header("Authorization", "Bearer plantedvalue")
                .build()
        val received = ReceivedFiles(File(File(root, "cache"), RECEIVED_DIR))
        return FileDownloader(OkHttpClient(), link, received) to received
    }

    private fun everyFile(): List<String> =
        root
            .walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(root).path }
            .toList()

    @Test
    fun `a finished download holds the bytes as cache received fileId and leaves no part file`() {
        server.enqueue(MockResponse().setResponseCode(OK).setBody(Buffer().write(BYTES)))
        val (downloader, received) = downloader()
        val moved = mutableListOf<Long>()
        val result = downloader.download(FILE_ID, moved::add)
        val file = File(received.dir, FILE_ID)
        assertEquals(DownloadResult.Saved(file), result)
        assertArrayEquals(BYTES, file.readBytes())
        assertEquals(listOf("cache/$RECEIVED_DIR/$FILE_ID"), everyFile())
        assertEquals(BYTES.size.toLong(), moved.last())
        assertEquals(file, received.fileOf(FILE_ID))
    }

    @Test
    fun `the request is the configured server's files path with the link token, never a host from a frame`() {
        server.enqueue(MockResponse().setResponseCode(OK).setBody("x"))
        downloader().first.download(FILE_ID) {}
        val request = server.takeRequest(WAIT_S, TimeUnit.SECONDS) ?: error("no request")
        assertEquals("GET", request.method)
        assertEquals(FILES_PATH + FILE_ID, request.path)
        assertEquals("Bearer plantedvalue", request.getHeader("Authorization"))
    }

    @Test
    fun `a fileId that is not a ULID is refused before any request and nothing is written`() {
        val (downloader, _) = downloader()
        listOf("../../shared_prefs/x.xml", "01JD5Z7Q8G1M3T6N7P8R9S0V1", "", "a/b").forEach {
            assertEquals(DownloadResult.Failed(DownloadFailure.BAD_ID), downloader.download(it) {})
        }
        assertEquals(0, server.requestCount)
        assertEquals(emptyList<String>(), everyFile())
    }

    @Test
    fun `410 reads as expired and leaves no file`() {
        server.enqueue(MockResponse().setResponseCode(GONE))
        val (downloader, received) = downloader()
        assertEquals(DownloadResult.Failed(DownloadFailure.EXPIRED), downloader.download(FILE_ID) {})
        assertNull(received.fileOf(FILE_ID))
        assertEquals(emptyList<String>(), everyFile())
    }

    @Test
    fun `a network error mid-body deletes the partial file`() {
        val big = ByteArray(BIG) { it.toByte() }
        server.enqueue(
            MockResponse()
                .setResponseCode(OK)
                .setBody(Buffer().write(big))
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )
        val (downloader, received) = downloader()
        val moved = mutableListOf<Long>()
        assertEquals(DownloadResult.Failed(DownloadFailure.NO_CONNECTION), downloader.download(FILE_ID, moved::add))
        assertNull(received.fileOf(FILE_ID))
        assertEquals(emptyList<String>(), everyFile())
        assertTrue(moved.isNotEmpty(), "some bytes were stored before the cut")
    }

    @Test
    fun `any other answer reads as download failed and leaves no file`() {
        listOf(NOT_FOUND, UNAUTHORIZED, OOPS).forEach { server.enqueue(MockResponse().setResponseCode(it)) }
        val (downloader, _) = downloader()
        repeat(THREE) {
            assertEquals(DownloadResult.Failed(DownloadFailure.DOWNLOAD_FAILED), downloader.download(FILE_ID) {})
        }
        assertEquals(emptyList<String>(), everyFile())
    }

    @Test
    fun `the wipe deletes every received and part file and unlinks a planted link without following it`() {
        val (_, received) = downloader()
        received.dir.mkdirs()
        File(received.dir, FILE_ID).writeBytes(BYTES)
        File(received.dir, "$FILE_ID.part").writeBytes(BYTES)
        val outside = File(root, "chat.book").apply { writeBytes(BYTES) }
        Files.createSymbolicLink(File(received.dir, "link").toPath(), outside.toPath())
        assertTrue(received.wipe())
        assertFalse(received.dir.exists())
        assertArrayEquals(BYTES, outside.readBytes())
    }

    private companion object {
        private const val FILE_ID = "01JD5Z7Q8G1M3T6N7P8R9S0V1W"
        private val BYTES = "planted file bytes".toByteArray()
        private const val OK = 200
        private const val GONE = 410
        private const val NOT_FOUND = 404
        private const val UNAUTHORIZED = 401
        private const val OOPS = 500
        private const val THREE = 3
        private const val BIG = 512 * 1024
        private const val WAIT_S = 5L
    }
}
