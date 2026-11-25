// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkReply
import app.hudcompanion.hermeslink.link.files.DownloadFailure
import app.hudcompanion.hermeslink.link.files.DownloadResult
import app.hudcompanion.hermeslink.link.files.RECEIVED_DIR
import app.hudcompanion.hermeslink.link.files.ReceivedFiles
import app.hudcompanion.protocol.generated.FileKind
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.MsgOutFile
import app.hudcompanion.protocol.generated.MsgOutKind
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant

/**
 * The agent's files in the chat model and the chat log: a `msg.out.file` becomes the answer card's file value with no
 * download, the card comes back after a restart with its state, and a download's end changes the card as the UX says.
 * The downloader is a port here; its HTTP side has its own test against a fake `/files` server.
 */
class ChatReceivedFilesTest {
    private val dir: File = Files.createTempDirectory("chat-received").toFile()
    private val received = ReceivedFiles(File(File(dir, "cache"), RECEIVED_DIR))
    private val calls = mutableListOf<String>()

    @AfterEach
    fun stop() {
        dir.deleteRecursively()
    }

    private fun fileReply(text: String = "File: report.pdf"): LinkReply {
        val file = MsgOutFile(FILE_ID, "report.pdf", SIZE, "application/pdf", FileKind.DOCUMENT, EXPIRES)
        val body = MsgOutBody(MsgOutKind.ANSWER, text, "glasses:work", true, file = file)
        return LinkReply(null, body, ulid(), TS)
    }

    private fun downloads(
        rig: ChatRig,
        answer: DownloadResult?,
    ): ChatDownloads =
        ChatDownloads(rig.log, received) {
            answer?.let { result ->
                FileDownload { id, _ ->
                    calls += id
                    result
                }
            }
        }

    private fun cardFile(rig: ChatRig): ChatFile =
        rig.messages
            .single()
            .files
            .single()

    @Test
    fun `a msg out with a file is one answer card with its caption and the file fields, nothing downloaded`() {
        val rig = ChatRig(dir)
        downloads(rig, DownloadResult.Failed(DownloadFailure.DOWNLOAD_FAILED))
        rig.log.replied(fileReply())
        val card = rig.messages.single()
        assertEquals("File: report.pdf", card.text)
        assertFalse(card.mine)
        val expected =
            ChatFile("report.pdf", SIZE, "application/pdf", FILE_ID, "document", Instant.parse(EXPIRES).toEpochMilli())
        assertEquals(listOf(expected), card.files)
        assertEquals(emptyList<String>(), calls)
        assertFalse(received.dir.exists())
    }

    @Test
    fun `after a restart the file card shows again with name, size, kind and expired state, no file saved`() {
        val rig = ChatRig(dir)
        rig.log.replied(fileReply())
        downloads(rig, DownloadResult.Failed(DownloadFailure.EXPIRED)).fetch(FILE_ID) {}
        val again = rig.restarted()
        val file = cardFile(again)
        assertEquals(listOf("report.pdf", "document", "true"), listOf(file.name, file.kind, file.expired.toString()))
        assertEquals(SIZE, file.size)
        assertFalse(received.dir.exists())
    }

    @Test
    fun `410 marks the card expired and keeps it, and a file already on the phone still opens without a request`() {
        val rig = ChatRig(dir)
        rig.log.replied(fileReply())
        val gone = downloads(rig, DownloadResult.Failed(DownloadFailure.EXPIRED)).fetch(FILE_ID) {}
        assertEquals(DownloadResult.Failed(DownloadFailure.EXPIRED), gone)
        assertTrue(cardFile(rig).expired)
        assertEquals(1, rig.messages.size)
        received.dir.mkdirs()
        val kept = File(received.dir, FILE_ID).apply { writeBytes(byteArrayOf(1)) }
        assertEquals(DownloadResult.Saved(kept), downloads(rig, null).fetch(FILE_ID) {})
        assertEquals(listOf(FILE_ID), calls)
    }

    @Test
    fun `a failed download leaves the card as it was, so a tap starts again`() {
        val rig = ChatRig(dir)
        rig.log.replied(fileReply())
        val cut = downloads(rig, DownloadResult.Failed(DownloadFailure.NO_CONNECTION)).fetch(FILE_ID) {}
        assertEquals(DownloadResult.Failed(DownloadFailure.NO_CONNECTION), cut)
        assertFalse(cardFile(rig).expired)
        assertEquals(DownloadResult.Failed(DownloadFailure.NO_CONNECTION), downloads(rig, null).fetch(FILE_ID) {})
        assertEquals(listOf(FILE_ID), calls)
    }

    @Test
    fun `the received files live only under the app-private cache dir, by fileId`() {
        val rig = ChatRig(dir)
        rig.log.replied(fileReply())
        received.dir.mkdirs()
        File(received.dir, FILE_ID).writeBytes(byteArrayOf(1))
        val saved = downloads(rig, null).fetch(FILE_ID) {} as DownloadResult.Saved
        assertEquals(File(dir, "cache/$RECEIVED_DIR/$FILE_ID"), saved.file)
        assertEquals(null, received.fileOf("../../files/chat"))
    }

    @Test
    fun `a book of the version before agent files still reads, his files without ids`() {
        val his = ChatFile("a.txt", SIZE, "text/plain")
        val message =
            ChatMessage("m1", NOW, true, null, null, ChatOrigin.TYPED, "", null, ChatState.SENT, files = listOf(his))
        val book = ChatBook(messages = listOf(message))
        val now = ChatCodec.encode(book).toMutableList()
        now[Int.SIZE_BYTES - 1] = OLD_VERSION.toByte()
        val at = now.size - PICK_COUNTS * Int.SIZE_BYTES - AGENT_FIELDS_BYTES
        repeat(AGENT_FIELDS_BYTES) { now.removeAt(at) }
        assertEquals(book, ChatCodec.decode(now.toByteArray()))
    }

    private companion object {
        private const val FILE_ID = "01JD5Z7Q8G1M3T6N7P8R9S0V1W"
        private const val SIZE = 3_145_728L
        private const val EXPIRES = "2027-01-16T08:00:00Z"
        private const val OLD_VERSION = 3
        private const val PICK_COUNTS = 3

        /** Two absent texts (4 bytes each), the absent expiry (8) and the expired flag (1) of one file. */
        private const val AGENT_FIELDS_BYTES = 17
    }
}
