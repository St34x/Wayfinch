// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.conversation.ChatBook
import app.hudcompanion.conversation.ChatFile
import app.hudcompanion.conversation.ChatMessage
import app.hudcompanion.conversation.ChatOrigin
import app.hudcompanion.conversation.ChatState
import app.hudcompanion.conversation.ChatView
import app.hudcompanion.hermeslink.link.LinkAgents
import app.hudcompanion.sat.ManifestRules
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

/**
 * The composer's pending files without a device: a pick adds one chip, the same file twice adds nothing, a known size
 * over the server's cap adds no chip and sets the one reason line, which any later pick or remove clears; the cap is
 * written in 1024 steps (524288000 bytes = 500 MB); names lose control and bidi characters; the cap reaches the tab
 * from the last live `welcome` only.
 */
class AssistantFilesTest {
    private val photo = PendingFile("content://picker/1", "IMG_4021.jpg", 4_200_000, "image/jpeg")
    private val report = PendingFile("content://picker/2", "report.pdf", null, "application/pdf")

    @Test
    fun `a pick adds one chip, a second file a second chip, the same file again nothing`() {
        val one = PendingFiles().picked(photo, CAP)
        assertEquals(listOf(photo), one.files)
        val two = one.picked(report, CAP)
        assertEquals(listOf(photo, report), two.files)
        assertEquals(two.files, two.picked(photo.copy(name = "again.jpg"), CAP).files)
    }

    @Test
    fun `a known size over the cap adds no chip and sets the line, the next pick or a remove clears it`() {
        val big = photo.copy(uri = "content://picker/3", size = CAP + 1)
        val refused = PendingFiles(listOf(photo)).picked(big, CAP)
        assertEquals(listOf(photo), refused.files)
        assertTrue(refused.tooLarge)
        assertFalse(refused.picked(report, CAP).tooLarge)
        assertFalse(refused.picked(null, CAP).tooLarge)
        val removed = refused.removed(photo.uri)
        assertFalse(removed.tooLarge)
        assertTrue(removed.files.isEmpty())
        assertFalse(PendingFiles().picked(photo.copy(size = CAP), CAP).tooLarge, "exactly the cap passes")
    }

    @Test
    fun `an unknown size, no cap and a cap of 0 never refuse a pick`() {
        assertFalse(overCap(null, CAP))
        assertFalse(overCap(CAP * 2, null))
        assertFalse(overCap(CAP * 2, 0))
        assertTrue(overCap(CAP + 1, CAP))
        assertEquals(listOf(report), PendingFiles().picked(report, 1).files)
    }

    @Test
    fun `the server's cap reads 500 MB for 524288000 bytes, in 1024 steps`() {
        assertEquals("500" to SizeUnit.MB, binarySize(CAP, Locale.US))
        assertEquals("2" to SizeUnit.GB, binarySize(2_147_483_648, Locale.US))
        assertEquals("1.5" to SizeUnit.KB, binarySize(1_536, Locale.US))
        assertEquals("1,5" to SizeUnit.KB, binarySize(1_536, Locale.GERMANY))
        assertEquals("900" to SizeUnit.BYTES, binarySize(900, Locale.US))
        assertEquals("1024" to SizeUnit.GB, binarySize(1_099_511_627_776, Locale.US), "GB is the largest unit")
    }

    @Test
    fun `a shown name has no control or bidi characters, and an empty one is no name`() {
        assertEquals("IMG_4021.jpg", shownFileName("IMG_\u202e4021\u0000.jpg"))
        assertEquals("a b.txt", shownFileName(" a b.txt\u2066 "))
        assertNull(shownFileName("\u200f\u0007"))
        assertNull(shownFileName(null))
    }

    @Test
    fun `the cap of the last live welcome reaches the tab, none without one`() {
        val welcome = LinkAgents(lanes = listOf("assistant"), maxUpload = CAP)
        val chat = ChatView.of(ChatBook(), welcome, unreadable = false)
        assertEquals(CAP, chat.uploadCap)
        assertEquals(CAP, assistantChatUi(AssistantFacts(chat), null).uploadCap)
        assertNull(ChatView.of(ChatBook(), LinkAgents(), unreadable = false).uploadCap)
        assertNull(assistantChatUi(AssistantFacts(), null).uploadCap)
    }

    @Test
    fun `the app asks for no storage or media permission`() {
        val media = listOf("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "READ_MEDIA_AUDIO", "READ_EXTERNAL_STORAGE")
        (media + "MANAGE_EXTERNAL_STORAGE").forEach {
            assertTrue("android.permission.$it" in ManifestRules.DENIED_PERMISSIONS, it)
        }
    }

    @Test
    fun `the agent's file is one card under its caption, the caption as sent, nothing downloaded`() {
        val answer = agentAnswer("File: report.pdf", run = null, onPhone = false)
        assertEquals("File: report.pdf", answer.text)
        val card = answer.files.single()
        assertEquals(AgentFileLine.META, card.line)
        assertEquals("report.pdf" to "PDF", card.card.name to card.card.type)
        assertNull(card.card.share)
        assertFalse(card.dead(offline = false))
    }

    @Test
    fun `a running download shows done of total and a bar, and its dots and tap are dead`() {
        val card = agentAnswer("", AgentFileRun(AgentFileState.DOWNLOADING, done = 1_000L), onPhone = false).files[0]
        assertEquals(AgentFileLine.PROGRESS, card.line)
        assertEquals(1_000L, card.card.done)
        assertEquals(0.25f, card.card.share)
        assertTrue(card.dead(offline = false))
    }

    @Test
    fun `offline and not on the phone the card is dead with no extra word, a file on the phone keeps working`() {
        val away = agentAnswer("", run = null, onPhone = false).files[0]
        assertTrue(away.dead(offline = true))
        assertEquals(AgentFileLine.META, away.line)
        val kept = agentAnswer("", run = null, onPhone = true).files[0]
        assertFalse(kept.dead(offline = true))
        assertEquals(AgentFileLine.META, kept.line)
    }

    @Test
    fun `expired reads the expired line and is dead unless the file is on the phone`() {
        val gone = agentAnswer("", run = null, onPhone = false, expired = true).files[0]
        assertEquals(AgentFileLine.EXPIRED, gone.line)
        assertTrue(gone.dead(offline = false))
        assertFalse(agentAnswer("", run = null, onPhone = true, expired = true).files[0].dead(offline = false))
    }

    @Test
    fun `a failed download and an Open no app took each read their line and keep the dots and the tap`() {
        val failed = agentAnswer("", AgentFileRun(AgentFileState.FAILED), onPhone = false).files[0]
        assertEquals(AgentFileLine.FAILED, failed.line)
        assertFalse(failed.dead(offline = false))
        val noApp = agentAnswer("", AgentFileRun(AgentFileState.NO_APP), onPhone = true).files[0]
        assertEquals(AgentFileLine.NO_APP, noApp.line)
        assertFalse(noApp.dead(offline = false))
    }

    @Test
    fun `a failed save reads its line and keeps the dots and the tap`() {
        val saveFailed = agentAnswer("", AgentFileRun(AgentFileState.SAVE_FAILED), onPhone = true).files[0]
        assertEquals(AgentFileLine.SAVE_FAILED, saveFailed.line)
        assertFalse(saveFailed.dead(offline = false))
        assertFalse(saveFailed.dead(offline = true)) // the file is on the phone: the dots work with the link down
        // a download that runs still shows its share: the save line never hides the bar
        val running = agentAnswer("", AgentFileRun(AgentFileState.DOWNLOADING, 10L), onPhone = false).files[0]
        assertEquals(AgentFileLine.PROGRESS, running.line)
    }

    @Test
    fun `his own files carry no file id and never become agent cards`() {
        assertNull(agentFileCard(ChatFile("a.txt", 3L, "text/plain"), run = null, onPhone = false))
        val bare = ChatFile("README", 4_000L, "text/plain", fileId = FILE_ID, kind = "document")
        assertNull(agentFileCard(bare, run = null, onPhone = false)?.card?.type)
        assertEquals("document", agentFileCard(bare, run = null, onPhone = false)?.kind)
    }

    private fun agentAnswer(
        text: String,
        run: AgentFileRun?,
        onPhone: Boolean,
        expired: Boolean = false,
    ): AssistantItem.Answer {
        val file = ChatFile("report.pdf", 4_000L, "application/pdf", FILE_ID, "document", null, expired)
        val message =
            ChatMessage(
                "m1",
                1L,
                false,
                null,
                null,
                ChatOrigin.TYPED,
                text,
                null,
                ChatState.COMPLETE,
                files = listOf(file),
            )
        val items = chatItems(ChatView(), listOf(message)) { agentFileCard(it, run, onPhone) }
        return items.single() as AssistantItem.Answer
    }

    private companion object {
        private const val CAP = 524_288_000L
        private const val FILE_ID = "01JD6Q4B5Z8X9Y0W1V2U3T4S5R"
    }
}
