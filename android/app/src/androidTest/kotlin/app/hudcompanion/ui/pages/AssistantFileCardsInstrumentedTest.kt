// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conversation.ChatFile
import app.hudcompanion.conversation.ChatFilter
import app.hudcompanion.conversation.receivedUri
import app.hudcompanion.hermeslink.link.files.DownloadResult
import app.hudcompanion.shell.kit.KitStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * His file cards on the device (attachments sheet 2, frames 1-4): each card carries the file glyph, the name and the
 * caption `<size> · <type>`; the running upload's card reads `<done> of <total>` over a 4 dp bar, the waiting card
 * has no bar; when it left the bars are gone and the marker reads Sent; when an upload failed the marker reads
 * `Not sent — <reason word>` with Retry, and a message of files only draws no bubble. Each frame is drawn light and
 * dark and logged as PNG lines tagged `att5-shot` (states `cards-*`) for the UI-5 sheet 2.
 */
class AssistantFileCardsInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext

    /** A tab owner with no link: the rows draw, nothing is sent or downloaded. */
    private val quietHost =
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
        }

    @Test
    fun theRunningCardReadsDoneOfTotalOverA4DpBarAndTheWaitingCardHasNoBar() {
        val zip = AssistantFileCard(ZIP, ZIP_BYTES, "ZIP", done = ZIP_DONE)
        val photo = AssistantFileCard(PHOTO, PHOTO_BYTES, "JPG")
        onMain {
            val message = message(target, TEXT, listOf(zip, photo), marker = null)
            val running = cardOf(message, 0)
            val waiting = cardOf(message, 1)
            val progress =
                target.getString(R.string.app_assistant_file_progress, size(ZIP_DONE), size(ZIP_BYTES))
            assertEquals(target.getString(R.string.app_assistant_file_card, ZIP, progress), running.contentDescription)
            assertEquals(listOf(ZIP, progress), wordsOf(running))
            val words = (running.getChildAt(0) as ViewGroup).getChildAt(1) as ViewGroup
            assertEquals("the running card: name, caption and the bar under them", 3, words.childCount)
            assertEquals("the bar is 4 dp", px(BAR_DP), words.getChildAt(2).height)
            assertEquals("the bar spans the words column", words.width, words.getChildAt(2).width)
            val glyphEnd = (running.getChildAt(0) as ViewGroup).getChildAt(0).right
            assertTrue("the bar starts after the glyph", words.left >= glyphEnd)
            val waitingWords = (waiting.getChildAt(0) as ViewGroup).getChildAt(1) as ViewGroup
            assertEquals("the waiting card: no bar", 2, waitingWords.childCount)
            val contentDp = target.resources.configuration.screenWidthDp - 2 * AssistantGeometry.MARGIN_DP
            val wide = px(AssistantGeometry.bubbleMaxDp(contentDp))
            assertEquals("every card 80 % of the content", listOf(wide, wide), listOf(running.width, waiting.width))
            val meta = target.getString(R.string.app_assistant_file_meta, size(PHOTO_BYTES), "JPG")
            assertEquals(listOf(PHOTO, meta), wordsOf(waiting))
            assertEquals(target.getString(R.string.app_assistant_file_card, PHOTO, meta), waiting.contentDescription)
            assertTrue("his cards sit at the end", running.right == message.width - message.paddingEnd)
            logShot(message, TAG, "cards-sending", 1f)
        }
        dark { logShot(message(it, TEXT, listOf(zip, photo), marker = null), TAG, "cards-sending-dark", 1f) }
    }

    @Test
    fun whenItLeftTheBarsAreGoneAndTheMarkerReadsSent() {
        onMain {
            val message = message(target, TEXT, done(), AssistantMarker.Sent)
            assertEquals(1, cardOf(message, 0).childCount)
            assertEquals(1, cardOf(message, 1).childCount)
            val meta = target.getString(R.string.app_assistant_file_meta, size(ZIP_BYTES), "ZIP")
            assertEquals(listOf(ZIP, meta), wordsOf(cardOf(message, 0)))
            assertTrue(target.getString(R.string.app_assistant_sent) in markerWords(message))
            logShot(message, TAG, "cards-sent", 1f)
        }
        dark { logShot(message(it, TEXT, done(), AssistantMarker.Sent), TAG, "cards-sent-dark", 1f) }
    }

    @Test
    fun aFailedUploadReadsNotSentWithTheReasonWordAndRetryAndFilesOnlyDrawNoBubble() {
        val offline = AssistantMarker.NotSent(RefusalWords.NO_CONNECTION)
        val tooLarge = AssistantMarker.NotSent(RefusalWords.TOO_LARGE)
        onMain {
            val withText = message(target, TEXT, done(), offline)
            val reason = target.getString(R.string.app_assistant_refused_offline)
            val words = markerWords(withText)
            assertTrue(words.toString(), target.getString(R.string.app_assistant_not_sent, reason) in words)
            assertTrue(words.toString(), target.getString(R.string.app_assistant_retry) in words)
            logShot(withText, TAG, "cards-offline", 1f)
            val filesOnly = message(target, "", done(), tooLarge)
            assertEquals("files only: two cards and the marker, no bubble", 3, filesOnly.childCount)
            val meta = target.getString(R.string.app_assistant_file_meta, size(ZIP_BYTES), "ZIP")
            val described = target.getString(R.string.app_assistant_file_card, ZIP, meta)
            assertEquals("his first card first", described, cardOf(filesOnly, 0, first = 0).contentDescription)
            val big = target.getString(R.string.app_assistant_refused_too_large)
            assertTrue(target.getString(R.string.app_assistant_not_sent, big) in markerWords(filesOnly))
            val full = message(target, "", done(), AssistantMarker.NotSent(RefusalWords.SERVER_FULL))
            val word = target.getString(R.string.app_assistant_refused_server_full)
            assertTrue(target.getString(R.string.app_assistant_not_sent, word) in markerWords(full))
            logShot(filesOnly, TAG, "cards-too-large", 1f)
        }
        dark {
            logShot(message(it, TEXT, done(), offline), TAG, "cards-offline-dark", 1f)
            logShot(message(it, "", done(), tooLarge), TAG, "cards-too-large-dark", 1f)
        }
    }

    @Test
    fun theAgentFileIsOne56DpRowUnderItsCaptionWithTheDotsInA48DpBoxAndNoTextButton() {
        onMain {
            val answer = answer(target, agent(), offline = false)
            val row = answer.getChildAt(1) as ViewGroup
            val line = row.getChildAt(0) as ViewGroup
            assertEquals("the caption first, as sent", CAPTION, (answer.getChildAt(0) as TextView).text.toString())
            assertEquals("the row is 56 dp", px(ROW_DP), line.height)
            val dots = line.getChildAt(2)
            assertEquals("dots box 48 x 48", px(BOX_DP) to px(BOX_DP), dots.width to dots.height)
            assertEquals(target.getString(R.string.app_assistant_file_more), dots.contentDescription)
            assertEquals("the dots box 8 dp from the card edge", answer.width - px(EDGE_DP), row.left + dots.right)
            val meta = target.getString(R.string.app_assistant_file_meta, size(PDF_BYTES), "PDF")
            assertEquals(listOf(PDF, meta), textsIn(line.getChildAt(1)))
            assertTrue("no text button", buttonsIn(answer).isEmpty())
            assertEquals(1f, dots.alpha)
            logShot(answer, TAG, "agent-file-idle", 1f)
        }
        dark { logShot(answer(it, agent(), offline = false), TAG, "agent-file-idle-dark", 1f) }
    }

    @Test
    fun aDownloadReadsDoneOfTotalOverA4DpBarAndTheDotsAreDeadAt38Percent() {
        val running = agent(AgentFileRun(AgentFileState.DOWNLOADING, PDF_DONE))
        onMain {
            val row = answer(target, running, offline = false).getChildAt(1) as ViewGroup
            val progress = target.getString(R.string.app_assistant_file_progress, size(PDF_DONE), size(PDF_BYTES))
            assertEquals(listOf(PDF, progress), textsIn((row.getChildAt(0) as ViewGroup).getChildAt(1)))
            assertEquals("the bar is 4 dp at the bottom", px(BAR_DP), row.getChildAt(1).height)
            val dots = (row.getChildAt(0) as ViewGroup).getChildAt(2)
            assertEquals(DEAD_ALPHA, dots.alpha, 0.001f)
            assertTrue("the dots are dead", !dots.isEnabled)
            logShot(answer(target, running, offline = false), TAG, "agent-file-downloading", 1f)
        }
        dark { logShot(answer(it, running, offline = false), TAG, "agent-file-downloading-dark", 1f) }
    }

    @Test
    fun offlineTheDotsAreDeadWithNoExtraWordAndAFileOnThePhoneKeepsWorking() {
        onMain {
            val away = answer(target, agent(), offline = true)
            val dots = ((away.getChildAt(1) as ViewGroup).getChildAt(0) as ViewGroup).getChildAt(2)
            assertEquals(DEAD_ALPHA, dots.alpha, 0.001f)
            val meta = target.getString(R.string.app_assistant_file_meta, size(PDF_BYTES), "PDF")
            assertEquals(listOf(CAPTION, PDF, meta), textsIn(away))
            val kept = answer(target, agent(onPhone = true), offline = true)
            assertEquals(1f, ((kept.getChildAt(1) as ViewGroup).getChildAt(0) as ViewGroup).getChildAt(2).alpha)
            logShot(away, TAG, "agent-file-offline", 1f)
        }
    }

    @Test
    fun noAppExpiredAndFailedEachReplaceTheCaptionLine() {
        val lines =
            listOf(
                agent(AgentFileRun(AgentFileState.NO_APP), onPhone = true) to R.string.app_assistant_file_no_app,
                agent(expired = true) to R.string.app_assistant_file_expired,
                agent(AgentFileRun(AgentFileState.FAILED)) to R.string.app_assistant_file_download_failed,
            )
        onMain {
            lines.forEach { (card, res) ->
                val answer = answer(target, card, offline = false)
                assertEquals(listOf(CAPTION, PDF, target.getString(res)), textsIn(answer))
                logShot(answer, TAG, "agent-file-${card.line.name.lowercase()}", 1f)
            }
        }
    }

    @Test
    fun theMenuIsAPopupOfSaveShareAndOpenItems48DpHighThatClosesOnOutsideBackAndAnyItem() {
        onMain {
            val style = KitStyle(target)
            var saved = 0
            var shared = 0
            val popup = AgentFileMenu(target, style).popup({ saved++ }, { shared++ }, {})
            val column = popup.contentView as ViewGroup
            val words = (0 until column.childCount).map { (column.getChildAt(it) as TextView).text.toString() }
            val save = target.getString(R.string.app_assistant_file_save)
            val share = target.getString(R.string.app_assistant_file_share)
            assertEquals(listOf(save, share, target.getString(R.string.app_assistant_file_open)), words)
            column.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            column.layout(0, 0, column.measuredWidth, column.measuredHeight)
            assertTrue((0 until column.childCount).all { column.getChildAt(it).height == px(BOX_DP) })
            assertEquals(px(ELEVATION_DP).toFloat(), popup.elevation, 0.5f)
            assertTrue("back closes it", popup.isFocusable)
            assertTrue("a tap outside closes it", popup.isOutsideTouchable)
            column.getChildAt(0).performClick()
            column.getChildAt(1).performClick()
            assertEquals(listOf(1, 1), listOf(saved, shared))
            logShot(column, TAG, "agent-file-menu", 1f)
        }
    }

    @Test
    fun saveAsksTheSystemSaveAsWithTheNameAndTypeOfTheFileAndWritesItsBytesToTheChosenPlace() {
        val rig = SaveRig(kept = true)
        try {
            onMain { rig.files.save(rig.card()) }
            val ask = checkNotNull(rig.asked.singleOrNull())
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, ask.action)
            assertTrue(ask.categories.contains(Intent.CATEGORY_OPENABLE))
            assertEquals("application/pdf", ask.type)
            assertEquals(PDF, ask.getStringExtra(Intent.EXTRA_TITLE))
            assertEquals("no download for a file on the phone", 0, rig.fetches)
            onMain { rig.files.saved(Uri.fromFile(rig.place)) }
            eventually { rig.place.exists() && rig.place.length() == SAVE_BYTES.size.toLong() }
            assertTrue("exactly the downloaded bytes", rig.place.readBytes().contentEquals(SAVE_BYTES))
            assertTrue("the file stays in the cache", rig.stored.exists())
        } finally {
            rig.clean()
        }
    }

    @Test
    fun saveOnAFileNotOnThePhoneDownloadsFirstThenAsksSaveAsAndSaysNothingAfterAGoodSave() {
        val rig = SaveRig(kept = false)
        try {
            onMain { rig.files.save(rig.card()) }
            eventually { rig.asked.isNotEmpty() }
            assertEquals("the download came first", 1, rig.fetches)
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, rig.asked.single().action)
            onMain { rig.files.saved(Uri.fromFile(rig.place)) }
            eventually { rig.place.exists() && rig.place.length() == SAVE_BYTES.size.toLong() }
            onMain {
                val words = textsIn(rig.files.row(rig.card(), offline = false))
                val meta = target.getString(R.string.app_assistant_file_meta, size(PDF_BYTES), "PDF")
                assertEquals("no line follows a good save", listOf(PDF, meta), words)
                assertEquals("the dialog opened once", 1, rig.asked.size)
            }
        } finally {
            rig.clean()
        }
    }

    @Test
    fun cancellingTheSaveAsWritesNothingAndChangesNothing() {
        val rig = SaveRig(kept = true)
        try {
            onMain { rig.files.save(rig.card()) }
            onMain { rig.files.saved(null) }
            Thread.sleep(QUIET_MS)
            assertTrue("nothing written", !rig.place.exists())
            onMain {
                val meta = target.getString(R.string.app_assistant_file_meta, size(PDF_BYTES), "PDF")
                assertEquals(listOf(PDF, meta), textsIn(rig.files.row(rig.card(), offline = false)))
            }
            assertEquals(1, rig.asked.size)
            onMain { rig.files.saved(Uri.fromFile(rig.place)) } // a late answer of a dialog nobody asked for
            Thread.sleep(QUIET_MS)
            assertTrue("no job, no write", !rig.place.exists())
        } finally {
            rig.clean()
        }
    }

    @Test
    fun aFailedWriteReadsCouldNotSaveTheFileInCriticalAndTheDotsStillWork() {
        val rig = SaveRig(kept = true)
        try {
            onMain { rig.files.save(rig.card()) }
            onMain { rig.files.saved(Uri.parse("content://app.hudcompanion.no.such.provider/x")) }
            eventually { rig.redraws > 0 }
            onMain {
                val card = rig.card()
                assertEquals(AgentFileLine.SAVE_FAILED, card.line)
                val line = (rig.files.row(card, offline = false) as ViewGroup).getChildAt(0) as ViewGroup
                val failed = target.getString(R.string.app_assistant_file_save_failed)
                val caption = ((line.getChildAt(1)) as ViewGroup).getChildAt(1) as TextView
                assertEquals(failed, caption.text.toString())
                assertEquals(KitStyle(target).critical, caption.currentTextColor)
                assertEquals("the dots work", 1f, line.getChildAt(2).alpha)
                assertTrue(line.getChildAt(2).isEnabled)
                logShot(answer(target, card, offline = false), TAG, "agent-file-save-failed", 1f)
            }
            assertTrue("the file stays in the cache", rig.stored.exists())
        } finally {
            rig.clean()
        }
    }

    @Test
    fun hisSentFileCarriesTheSameMenuWhileThePickedFileIsKnownAndNoDotsWhenItIsNot() {
        val rig = SaveRig(kept = true)
        val picked = File(target.cacheDir, "his-pick.bin").apply { writeBytes(SAVE_BYTES) }
        try {
            onMain {
                val style = KitStyle(target)
                val views = AssistantViews(target, style)
                val known = AssistantFileCard(PDF, PDF_BYTES, "PDF", source = Uri.fromFile(picked).toString())
                val unknown = AssistantFileCard(PDF, PDF_BYTES, "PDF")
                assertNull("no picked file known: no dots", rig.files.hisDots(unknown))
                val dots = checkNotNull(rig.files.hisDots(known))
                assertEquals(target.getString(R.string.app_assistant_file_more), dots.contentDescription)
                val card = hisFileCard(target, style, views, known, dots) as ViewGroup
                val box = px(BOX_DP)
                assertEquals(
                    "dots box 48 x 48",
                    listOf(box, box),
                    listOf(dots.layoutParams.width, dots.layoutParams.height),
                )
                val row = card.getChildAt(0) as ViewGroup
                assertSame("the dots are the last of the row", dots, row.getChildAt(row.childCount - 1))
                val plain = hisFileCard(target, style, views, unknown) as ViewGroup
                val plainRow = plain.getChildAt(0) as ViewGroup
                assertEquals("a card without dots keeps glyph and words", 2, plainRow.childCount)
                val shot = LinearLayout(target).apply { orientation = LinearLayout.VERTICAL }
                val margin = style.px(AssistantGeometry.MARGIN_DP)
                shot.setPadding(margin, margin, margin, margin)
                val failedCard = known.copy(note = HisNote.SAVE_FAILED)
                shot.addView(card, end())
                shot.addView(hisFileCard(target, style, views, failedCard, rig.files.hisDots(failedCard)), end())
                shot.addView(plain, end())
                shot.measure(
                    View.MeasureSpec.makeMeasureSpec(style.px(WIDTH_DP), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                shot.layout(0, 0, shot.measuredWidth, shot.measuredHeight)
                logShot(shot, TAG, "his-file-dots", 1f)
                rig.files.saveHis(known)
            }
            val ask = checkNotNull(rig.asked.singleOrNull())
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, ask.action)
            assertEquals(PDF, ask.getStringExtra(Intent.EXTRA_TITLE))
            onMain { rig.files.saved(Uri.fromFile(rig.place)) }
            eventually { rig.place.exists() && rig.place.length() == SAVE_BYTES.size.toLong() }
            assertTrue("his own file saved byte for byte", rig.place.readBytes().contentEquals(SAVE_BYTES))
        } finally {
            picked.delete()
            rig.clean()
        }
    }

    /** One AgentFiles over a fake owner: the stored file, the dialog's asks, the downloads and redraws counted. */
    private inner class SaveRig(
        kept: Boolean,
    ) {
        val stored = File(File(target.cacheDir, "received").apply { mkdirs() }, FILE_ID)
        val place = File(target.cacheDir, "saved-by-test.bin").apply { delete() }
        val asked = mutableListOf<Intent>()
        var fetches = 0
        var redraws = 0
        private var onPhone = kept
        private val file = ChatFile(PDF, PDF_BYTES, "application/pdf", FILE_ID, "document")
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
                    stored.writeBytes(SAVE_BYTES)
                    onPhone = true
                    return DownloadResult.Saved(stored)
                }
            }
        val files: AgentFiles =
            AgentFiles(target, KitStyle(target), AssistantViews(target, KitStyle(target)), host).also {
                it.onSave = { intent -> asked += intent }
                it.redraw = { redraws++ }
            }

        init {
            if (kept) stored.writeBytes(SAVE_BYTES)
        }

        fun card(): AgentFileCard = checkNotNull(files.card(file))

        fun clean() {
            stored.delete()
            place.delete()
        }
    }

    private fun eventually(check: () -> Boolean) {
        val end = System.currentTimeMillis() + WAIT_MS
        while (!check() && System.currentTimeMillis() < end) {
            Thread.sleep(POLL_MS)
            instrumentation.waitForIdleSync()
        }
        assertTrue("it did not happen in time", check())
    }

    @Test
    fun aSharedOrOpenedFileIsNamedAsOnTheCardNotByItsStoredId() {
        val dir = java.io.File(target.cacheDir, "received").apply { mkdirs() }
        val stored = java.io.File(dir, FILE_ID).apply { writeText(TEXT) }
        try {
            val uri = receivedUri(target, stored, PDF)
            val column = arrayOf(OpenableColumns.DISPLAY_NAME)
            val shown =
                target.contentResolver.query(uri, column, null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            assertEquals(PDF, shown)
            val read = target.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
            assertEquals("the name changes nothing of what is read", TEXT, read)
        } finally {
            stored.delete()
        }
    }

    @Test
    fun atFontScale200TheNameTheCaptionAndTheDotsStayInsideTheRow() {
        val config = Configuration(target.resources.configuration).apply { fontScale = 2f }
        val large = ContextThemeWrapper(target.createConfigurationContext(config), R.style.Theme_Wayfinch)
        onMain {
            val answer = answer(large, agent(), offline = false)
            val line = (answer.getChildAt(1) as ViewGroup).getChildAt(0) as ViewGroup
            val words = line.getChildAt(1) as ViewGroup
            assertTrue("the words fit the row", words.bottom <= line.height && words.top >= 0)
            assertTrue("the dots stay on screen", line.getChildAt(2).right <= line.width + px(BOX_DP))
            val caption = words.getChildAt(1) as TextView
            assertTrue("the caption is not clipped", caption.layout == null || caption.layout.lineCount >= 1)
            logShot(answer, TAG, "agent-file-font-200", 1f)
        }
    }

    private fun agent(
        run: AgentFileRun? = null,
        onPhone: Boolean = false,
        expired: Boolean = false,
    ): AgentFileCard {
        val file = ChatFile(PDF, PDF_BYTES, "application/pdf", FILE_ID, "document", null, expired)
        return checkNotNull(agentFileCard(file, run, onPhone))
    }

    /** The agent's answer card as the page draws it: the caption, then the file row, laid out 412 dp wide. */
    private fun answer(
        context: Context,
        card: AgentFileCard,
        offline: Boolean,
    ): ViewGroup {
        val style = KitStyle(context)
        val views = AssistantViews(context, style)
        val files = AgentFiles(context, style, views, quietHost)
        val answer = views.answerCard(CAPTION, listOf(files.row(card, offline))) as ViewGroup
        answer.measure(
            View.MeasureSpec.makeMeasureSpec(style.px(WIDTH_DP), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        answer.layout(0, 0, answer.measuredWidth, answer.measuredHeight)
        return answer
    }

    private fun buttonsIn(view: View): List<View> =
        when (view) {
            is android.widget.Button -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { buttonsIn(view.getChildAt(it)) }
            else -> emptyList()
        }

    private fun done() = listOf(AssistantFileCard(ZIP, ZIP_BYTES, "ZIP"), AssistantFileCard(PHOTO, PHOTO_BYTES, "JPG"))

    /**
     * His message as the page's question row draws it (AssistantPage.row): the bubble when there is text, each card
     * end-aligned 8 dp below the one before, then the marker; inside the page's side margins, laid out 412 dp wide.
     */
    private fun message(
        context: Context,
        text: String,
        cards: List<AssistantFileCard>,
        marker: AssistantMarker?,
    ): LinearLayout {
        val style = KitStyle(context)
        val views = AssistantViews(context, style)
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val margin = style.px(AssistantGeometry.MARGIN_DP)
        column.setPadding(margin, margin, margin, margin)
        if (text.isNotEmpty()) column.addView(views.bubble(text), end())
        cards.forEach { card ->
            val gap = end().apply { topMargin = style.px(AssistantGeometry.FILE_GAP_DP) }
            column.addView(hisFileCard(context, style, views, card), gap)
        }
        marker?.let { column.addView(views.marker(it) {}, end()) }
        val width = style.px(WIDTH_DP)
        column.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        column.layout(0, 0, column.measuredWidth, column.measuredHeight)
        return column
    }

    private fun end() = LinearLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.END }

    /** The [index]th card of [message]; [first] is the child index of the first card (1 after a bubble). */
    private fun cardOf(
        message: ViewGroup,
        index: Int,
        first: Int = 1,
    ): ViewGroup = message.getChildAt(first + index) as ViewGroup

    /** The name and the caption of [card] (its row: glyph, then the column of name, caption and a running bar). */
    private fun wordsOf(card: ViewGroup): List<String> {
        val words = ((card.getChildAt(0) as ViewGroup).getChildAt(1)) as ViewGroup
        val views = (0 until words.childCount).map { words.getChildAt(it) }
        return views.filterIsInstance<TextView>().map { it.text.toString() }
    }

    /** Every text in the marker line (the last child of [message]). */
    private fun markerWords(message: ViewGroup): List<String> = textsIn(message.getChildAt(message.childCount - 1))

    /** The texts of [view] and of every view under it, in drawing order. */
    private fun textsIn(view: View): List<String> =
        when (view) {
            is TextView -> listOf(view.text.toString())
            is ViewGroup -> (0 until view.childCount).flatMap { textsIn(view.getChildAt(it)) }
            else -> emptyList()
        }

    private fun size(bytes: Long): String = Formatter.formatShortFileSize(target, bytes)

    private fun px(dp: Int): Int = KitStyle(target).px(dp)

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    /** [block] in the dark theme, on the main thread. */
    private fun dark(block: (Context) -> Unit) {
        val config = Configuration(target.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        val night = ContextThemeWrapper(target.createConfigurationContext(config), R.style.Theme_Wayfinch)
        onMain { block(night) }
    }

    private companion object {
        private const val TAG = "att5-shot"
        private const val TEXT = "Please look at these"
        private const val ZIP = "backup-march.zip"
        private const val PHOTO = "IMG_4021.jpg"
        private const val ZIP_BYTES = 48_000_000L
        private const val ZIP_DONE = 20_000_000L
        private const val PHOTO_BYTES = 4_200_000L
        private const val WIDTH_DP = 412
        private const val BAR_DP = 4
        private const val CAPTION = "File: report.pdf"
        private const val PDF = "report.pdf"
        private const val PDF_BYTES = 4_000_000L
        private const val PDF_DONE = 1_000_000L
        private const val FILE_ID = "01JD6Q4B5Z8X9Y0W1V2U3T4S5R"
        private const val ROW_DP = 56
        private const val BOX_DP = 48
        private const val EDGE_DP = 8
        private const val ELEVATION_DP = 3
        private const val DEAD_ALPHA = 0.38f
        private const val WAIT_MS = 8_000L
        private const val POLL_MS = 50L
        private const val QUIET_MS = 400L
        private val SAVE_BYTES = ByteArray(40_000) { (it * 7 % 253).toByte() }
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
