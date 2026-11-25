// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.R
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.files.OutgoingFile
import app.hudcompanion.hermeslink.link.files.UploadFailure
import app.hudcompanion.hermeslink.link.files.UploadProgress
import app.hudcompanion.hermeslink.link.files.UploadSource
import app.hudcompanion.hermeslink.link.session.LinkSend
import app.hudcompanion.service.LinkChange
import app.hudcompanion.ui.pages.AssistantFacts
import app.hudcompanion.ui.pages.AssistantItem
import app.hudcompanion.ui.pages.AssistantMarker
import app.hudcompanion.ui.pages.RefusalWords
import app.hudcompanion.ui.pages.assistantChatUi
import app.hudcompanion.ui.pages.chatItems
import app.hudcompanion.ui.pages.notSentWords
import app.hudcompanion.ui.pages.refusalWordRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** A link with lanes that also uploads: [answers] are the uploader's results in turn, [ids] every upload id it saw. */
internal class FilesLink(
    val lanes: LaneLink,
) : ConversationLink by lanes {
    val answers = ArrayDeque<UploadFailure?>()
    val ids = CopyOnWriteArrayList<String>()
    val sentFiles = CopyOnWriteArrayList<List<String>>()

    override fun sendTo(
        text: String,
        lane: String?,
        fileIds: List<String>,
    ): LinkSend {
        sentFiles += fileIds
        return lanes.sendTo(text, lane)
    }

    override fun uploader(): FileUpload = FileUpload { files, progress -> uploadAll(files, progress) }

    private fun uploadAll(
        files: List<OutgoingFile>,
        progress: UploadProgress,
    ): UploadFailure? {
        val failure = synchronized(answers) { answers.removeFirstOrNull() }
        for ((index, file) in files.withIndex().filter { it.value.fileId == null }) {
            ids += file.uploadId
            if (failure != null) return failure
            progress.moved(index, file.source.size ?: 0L)
            file.stored(ulid())
        }
        return null
    }
}

/** His message with files (attachments UX steps 8-10): listed at once, uploaded, then one `msg.in`, or Not sent. */
class ChatUploadsTest {
    @TempDir
    lateinit var dir: File

    private val chat by lazy { ChatRig(dir) }
    private val link by lazy { FilesLink(LaneLink(chat.log)) }
    private val main = Executors.newSingleThreadExecutor { Thread(it, "fake-main") }
    private val io = Executors.newSingleThreadExecutor { Thread(it, "fake-io") }
    private val scope = CoroutineScope(SupervisorJob() + main.asCoroutineDispatcher())
    private val store = MemoryConversationStore()
    private val events =
        object : ConversationEvents {
            override fun answered(text: String) = Unit

            override fun revoked() = Unit

            override fun linkChanged(change: LinkChange) = Unit
        }
    private val controller =
        ConversationController(store, scope, events, ConversationVoice(), io.asCoroutineDispatcher())

    @AfterEach
    fun close() {
        scope.cancel()
        main.shutdownNow()
        io.shutdownNow()
    }

    private fun up() {
        controller.attach(link)
        link.lanes.status.value = LinkStatus(connected = true)
        until { store.value.link.connected }
    }

    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + WAIT_MS
        while (!done() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        Thread.sleep(POLL_MS)
        assertTrue(done(), "timed out")
    }

    private fun source(
        name: String,
        size: Long = SIZE,
    ) = UploadSource(name, "text/plain", size) { ByteArrayInputStream(ByteArray(size.toInt())) }

    private fun mine(): ChatMessage = chat.messages.single { it.mine }

    private fun question(): AssistantItem.Question =
        chatItems(chat.view, chat.messages, store.value.uploads).single() as AssistantItem.Question

    @Test
    fun `every upload 201 then one msg in with the file ids leaves and the marker reads Sent`() {
        up()
        assertTrue(controller.sendFiles("look", listOf(source("a.txt"), source("b.pdf")), true, link))
        until { mine().state == ChatState.SENT }
        assertEquals(listOf("look"), link.lanes.frames.map { it.first })
        assertEquals(2, link.sentFiles.single().size)
        val picked = listOf(ChatFile("a.txt", SIZE, "text/plain"), ChatFile("b.pdf", SIZE, "text/plain"))
        assertEquals(picked, mine().files)
        assertEquals(AssistantMarker.Sent, question().marker)
        assertEquals(listOf("PDF"), question().files.drop(1).map { it.type })
        assertTrue(store.value.uploads.isEmpty(), "the bars are gone")
    }

    @Test
    fun `files only are a message with no text and the cards carry no bubble text`() {
        up()
        assertTrue(controller.sendFiles("", listOf(source("IMG_4021.jpg")), true, link))
        until { mine().state == ChatState.SENT }
        assertEquals("", question().text)
        assertEquals("IMG_4021.jpg", question().files.single().name)
    }

    @Test
    fun `a failing upload sends no msg in and reads Not sent with its reason word, never a code`() {
        up()
        link.answers += UploadFailure.SERVER_FULL
        assertTrue(controller.sendFiles("look", listOf(source("a.txt")), true, link))
        until { mine().state == ChatState.NOT_SENT }
        assertTrue(link.lanes.frames.isEmpty())
        assertEquals(NotSentReason.SERVER_FULL, mine().notSent)
        assertEquals(AssistantMarker.NotSent(RefusalWords.SERVER_FULL), question().marker)
    }

    @Test
    fun `the five upload failures read as the five words of the attachments UX`() {
        val words =
            mapOf(
                UploadFailure.NO_CONNECTION to R.string.app_assistant_refused_offline,
                UploadFailure.TOO_LARGE to R.string.app_assistant_refused_too_large,
                UploadFailure.SERVER_FULL to R.string.app_assistant_refused_server_full,
                UploadFailure.UPLOAD_FAILED to R.string.app_assistant_refused_upload_failed,
                UploadFailure.FILE_GONE to R.string.app_assistant_refused_file_gone,
            )
        words.forEach { (failure, res) ->
            assertEquals(res, refusalWordRes(notSentWords(notSentOf(failure))), failure.name)
        }
    }

    @Test
    fun `Retry uses the same upload ids and exactly one msg in leaves on success`() {
        up()
        link.answers += UploadFailure.NO_CONNECTION
        controller.sendFiles("look", listOf(source("a.txt")), true, link)
        until { mine().state == ChatState.NOT_SENT }
        val first = link.ids.toList()
        assertTrue(controller.retryFiles(mine().id, link))
        until { mine().state == ChatState.SENT }
        assertEquals(first, link.ids.drop(first.size), "the same upload id on Retry")
        assertEquals(1, link.lanes.frames.size, "exactly one msg.in")
    }

    @Test
    fun `Retry of a message whose picked files are gone reads file no longer available`() {
        up()
        link.answers += UploadFailure.UPLOAD_FAILED
        controller.sendFiles("look", listOf(source("a.txt")), true, link)
        until { mine().state == ChatState.NOT_SENT }
        val restarted = ConversationController(store, scope, events, ConversationVoice(), io.asCoroutineDispatcher())
        assertFalse(restarted.retryFiles(mine().id, link))
        assertEquals(NotSentReason.FILE_GONE, mine().notSent)
        assertTrue(link.lanes.frames.isEmpty())
    }

    @Test
    fun `nothing is listed without a link, and the chat keeps no file`() {
        controller.attach(link)
        assertFalse(controller.sendFiles("look", listOf(source("a.txt")), true, link))
        assertTrue(chat.messages.isEmpty())
    }

    @Test
    fun `Send takes files with an empty text, and nothing while the link is down`() {
        val up = AssistantFacts(ChatView(), ConversationState(LinkStatus(connected = true)), available = true)
        val down = AssistantFacts(ChatView(), ConversationState(), available = true)
        assertTrue(assistantChatUi(up, null).canSend(up, "", files = 1))
        assertFalse(assistantChatUi(up, null).canSend(up, "", files = 0))
        assertFalse(assistantChatUi(down, null).canSend(down, "", files = 1))
    }

    @Test
    fun `the running upload gives the card its share and the waiting card none`() {
        val files = listOf(ChatFile("a.txt", SIZE, null), ChatFile("b.txt", SIZE, null))
        val message = message("local-1", ChatState.UPLOADING, files)
        val items = chatItems(chat.view, listOf(message), mapOf("local-1" to UploadShare(0, SIZE / 2)))
        val cards = (items.single() as AssistantItem.Question).files
        assertTrue(cards[0].share == 0.5f, "half of the running file")
        assertNull(cards[1].share, "waiting: no bar")
        assertNull((items.single() as AssistantItem.Question).marker, "uploading: no marker yet")
    }

    @Test
    fun `progress reaches the list at most once per percent`() {
        val shares = CopyOnWriteArrayList<UploadShare>()
        val file = OutgoingFile(source("a.txt", size = 1000))
        val progress = sharedProgress(listOf(file)) { shares += it }
        (0L..1000L).forEach { progress.moved(0, it) }
        assertEquals(101, shares.size)
    }

    @Test
    fun `his files survive the sealed store and an older book reads without files`() {
        val files = listOf(ChatFile("a.txt", SIZE, "text/plain"), ChatFile("b", null, null))
        val book = ChatBook(messages = listOf(message("m1", ChatState.SENT, files)))
        assertEquals(book, ChatCodec.decode(ChatCodec.encode(book)))
        // version 2: the same layout without the file count after each message's parts (the 4 bytes before the
        // three empty pick counts at the end)
        val plain = ChatBook(messages = listOf(message("m1", ChatState.SENT, emptyList())))
        val now = ChatCodec.encode(plain).toMutableList()
        now[Int.SIZE_BYTES - 1] = 2.toByte()
        val at = now.size - PICK_COUNTS * Int.SIZE_BYTES - Int.SIZE_BYTES
        repeat(Int.SIZE_BYTES) { now.removeAt(at) }
        val read = ChatCodec.decode(now.toByteArray())
        assertEquals(emptyList<ChatFile>(), read.messages.single().files)
    }

    private fun message(
        id: String,
        state: ChatState,
        files: List<ChatFile>,
    ) = ChatMessage(id, NOW, true, null, null, ChatOrigin.TYPED, "", null, state, files = files)

    private companion object {
        const val SIZE = 4_200L
        const val WAIT_MS = 5_000L
        const val POLL_MS = 20L
        const val PICK_COUNTS = 3
    }
}
