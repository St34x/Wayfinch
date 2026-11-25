// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.files

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * One `POST /files/` over the uploader against a fake server on plain HTTP (the link's TLS parts have their own
 * tests): what the request carries, how each answer reads, and the wait after a `503`. Planted values only.
 */
class FileUploaderTest {
    private val server = MockWebServer().apply { start() }
    private val waits = mutableListOf<Duration>()

    @AfterEach
    fun stop() = server.shutdown()

    private fun uploader(settings: UploadSettings = UploadSettings()): FileUploader {
        val link =
            Request
                .Builder()
                .url(server.url("/ws"))
                .header("Authorization", "Bearer plantedvalue")
                .build()
        return FileUploader(OkHttpClient(), link, settings) { waits += it }
    }

    private fun source(
        bytes: ByteArray = BYTES,
        name: String = "report 1.pdf",
    ) = UploadSource(name, "application/pdf", bytes.size.toLong()) { ByteArrayInputStream(bytes) }

    private fun stored(id: String = FILE_ID) =
        MockResponse().setResponseCode(CREATED).setBody("{\"fileId\":\"$id\",\"size\":5,\"kind\":\"document\"}")

    private fun taken(): RecordedRequest = server.takeRequest(WAIT_S, TimeUnit.SECONDS) ?: error("no request")

    @Test
    fun `a stored file gives its fileId, the request carries the token, name, upload id and bytes`() {
        server.enqueue(stored())
        val result = uploader().upload(source(), UPLOAD_ID) {}
        assertEquals(UploadResult.Stored(FILE_ID), result)
        val request = taken()
        assertEquals("POST", request.method)
        assertEquals(FILES_PATH, request.path)
        assertEquals("Bearer plantedvalue", request.getHeader("Authorization"))
        assertEquals("report%201.pdf", request.getHeader("X-File-Name"))
        assertEquals(UPLOAD_ID, request.getHeader("X-Upload-Id"))
        assertEquals("application/pdf", request.getHeader("Content-Type"))
        assertEquals("5", request.getHeader("Content-Length"))
        assertEquals(String(BYTES), request.body.readUtf8())
    }

    @Test
    fun `413, 507 and any other answer read as file too large, server is full and upload failed`() {
        val codes = listOf(TOO_LARGE, FULL, BAD, FORBIDDEN, GONE_ROUTE, OOPS)
        codes.forEach { server.enqueue(MockResponse().setResponseCode(it)) }
        val reasons = List(SIX) { (uploader().upload(source(), UPLOAD_ID) {} as UploadResult.Failed).failure }
        val other = UploadFailure.UPLOAD_FAILED
        assertEquals(listOf(UploadFailure.TOO_LARGE, UploadFailure.SERVER_FULL, other, other, other, other), reasons)
    }

    @Test
    fun `a 503 waits 2 s, or a longer Retry-After, and sends again with the same upload id`() {
        server.enqueue(MockResponse().setResponseCode(BUSY))
        server.enqueue(MockResponse().setResponseCode(BUSY).setHeader("Retry-After", "5"))
        server.enqueue(stored())
        val result = uploader().upload(source(), UPLOAD_ID) {}
        assertEquals(UploadResult.Stored(FILE_ID), result)
        assertEquals(listOf(Duration.ofSeconds(2), Duration.ofSeconds(RETRY_AFTER_S)), waits)
        val bodies = List(THREE) { taken() }
        assertEquals(List(THREE) { UPLOAD_ID }, bodies.map { it.getHeader("X-Upload-Id") })
        assertEquals(List(THREE) { String(BYTES) }, bodies.map { it.body.readUtf8() }, "the stream is opened afresh")
    }

    @Test
    fun `the 503 wait and repeats are settings and a spent cap reads upload failed`() {
        repeat(THREE) { server.enqueue(MockResponse().setResponseCode(BUSY)) }
        val settings = UploadSettings(busyWait = Duration.ofSeconds(SLOW_WAIT_S), busyRetries = 1)
        val result = uploader(settings).upload(source(), UPLOAD_ID) {}
        assertEquals(UploadResult.Failed(UploadFailure.UPLOAD_FAILED), result)
        assertEquals(listOf(Duration.ofSeconds(SLOW_WAIT_S)), waits)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `a picked file that cannot be read any more is file no longer available`() {
        server.enqueue(stored())
        val gone = UploadSource("x.bin", null, null) { throw IOException("planted") }
        assertEquals(UploadResult.Failed(UploadFailure.FILE_GONE), uploader().upload(gone, UPLOAD_ID) {})
    }

    @Test
    fun `a server that hangs up before an answer is no connection`() {
        repeat(THREE) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)) }
        assertEquals(UploadResult.Failed(UploadFailure.NO_CONNECTION), uploader().upload(source(), UPLOAD_ID) {})
    }

    @Test
    fun `a 201 without a ulid fileId is upload failed, never a frame the codec refuses`() {
        server.enqueue(MockResponse().setResponseCode(CREATED).setBody("{\"fileId\":\"../x\"}"))
        assertEquals(UploadResult.Failed(UploadFailure.UPLOAD_FAILED), uploader().upload(source(), UPLOAD_ID) {})
    }

    @Test
    fun `a file of unknown size goes chunked and progress counts the bytes sent`() {
        server.enqueue(stored())
        val moved = mutableListOf<Long>()
        val unknown = UploadSource("notes.txt", "text/plain", null) { ByteArrayInputStream(BYTES) }
        assertEquals(UploadResult.Stored(FILE_ID), uploader().upload(unknown, UPLOAD_ID) { moved += it })
        assertEquals("chunked", taken().getHeader("Transfer-Encoding"))
        assertEquals(BYTES.size.toLong(), moved.last())
    }

    @Test
    fun `a name outside ascii is sent as percent-encoded utf-8 bytes`() {
        assertEquals("caf%C3%A9.pdf", percentEncoded("caf\u00e9.pdf"))
        assertEquals("a%2Fb%20c~", percentEncoded("a/b c~"))
    }

    private companion object {
        private const val FILE_ID = "01JDZQ7A1B2C3D4E5F6G7H8J9K"
        private const val UPLOAD_ID = "01JDZQ7A1B2C3D4E5F6G7H8J9M"
        private val BYTES = "plant".toByteArray()
        private const val CREATED = 201
        private const val BUSY = 503
        private const val TOO_LARGE = 413
        private const val FULL = 507
        private const val BAD = 400
        private const val FORBIDDEN = 403
        private const val GONE_ROUTE = 404
        private const val OOPS = 500
        private const val SIX = 6
        private const val THREE = 3
        private const val RETRY_AFTER_S = 5L
        private const val SLOW_WAIT_S = 7L
        private const val WAIT_S = 5L
    }
}
