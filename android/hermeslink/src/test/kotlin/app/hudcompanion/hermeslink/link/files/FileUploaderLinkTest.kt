// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.files

import app.hudcompanion.hermeslink.link.LinkRig
import app.hudcompanion.hermeslink.link.LinkSource
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The uploader over the real link planner and stores (the TLS MockWebServer of [LinkRig]): the same origin, the
 * device certificate and the stored token as the `/ws` upgrade, and no uploader without a connectable plan.
 */
class FileUploaderLinkTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    private fun source() =
        LinkSource({ LinkInputs(rig.trust.load(), rig.tokens.load(), rig.identity) }, rig.tls.planner())

    @Test
    fun `the upload rides the link's own mTLS plan with the stored origin, device certificate and token`() {
        rig.tls.server.enqueue(MockResponse().setResponseCode(CREATED).setBody("{\"fileId\":\"$FILE_ID\"}"))
        val uploader = filesUploader(source()) ?: error("no plan")
        val bytes = "plant".toByteArray()
        val file = UploadSource("a.txt", "text/plain", bytes.size.toLong()) { ByteArrayInputStream(bytes) }
        assertEquals(UploadResult.Stored(FILE_ID), uploader.upload(file, UPLOAD_ID) {})
        val request = rig.tls.server.takeRequest(WAIT_S, TimeUnit.SECONDS) ?: error("no request")
        assertEquals(FILES_PATH, request.path)
        assertEquals("Bearer ${rig.tls.token.value}", request.getHeader("Authorization"))
        val peers = request.handshake?.peerCertificates.orEmpty()
        assertTrue(peers.isNotEmpty(), "the device certificate was sent")
    }

    @Test
    fun `without an installed identity there is no uploader and nothing leaves`() {
        rig.identity = null
        assertNull(filesUploader(source()))
        assertEquals(0, rig.tls.server.requestCount)
    }

    private companion object {
        private const val CREATED = 201
        private const val FILE_ID = "01JDZQ7A1B2C3D4E5F6G7H8J9K"
        private const val UPLOAD_ID = "01JDZQ7A1B2C3D4E5F6G7H8J9M"
        private const val WAIT_S = 5L
    }
}
