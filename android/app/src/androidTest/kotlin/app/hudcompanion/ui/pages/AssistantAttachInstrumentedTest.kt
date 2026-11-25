// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.text.format.Formatter
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conversation.ChatBook
import app.hudcompanion.conversation.ChatView
import app.hudcompanion.conversation.ConversationState
import app.hudcompanion.conversation.DictationPorts
import app.hudcompanion.conversation.DictationRecorder
import app.hudcompanion.conversation.EditTextField
import app.hudcompanion.conversation.NativeAiEnv
import app.hudcompanion.conversation.NativeAiSpeech
import app.hudcompanion.conversation.PhoneDictation
import app.hudcompanion.hermeslink.link.LinkAgents
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.weather.AskPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * The composer's attach glyph and pending file chips on the device (attachments sheet 1, frames 1 and 4): the
 * paperclip inside the field's start while the server takes files, none without `maxUpload`; a pick read through the
 * real provider metadata (a file of the debug FileProvider) becomes a chip `name · size` in a 48 dp row at the field's
 * top, the field grows by that row and the text row keeps its place; the x removes it over a 48 dp target; a file over
 * the cap gives the one line `Too large. The limit is 500 MB.`; offline the glyph is dim and dead and the chips stay.
 * Each state is drawn light and dark and logged as PNG lines tagged `att5-shot` for the UI-5 sheet.
 */
class AssistantAttachInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val made = ArrayList<File>()

    @After
    fun cleanUp() {
        scope.cancel()
        made.forEach { it.delete() }
    }

    @Test
    fun theAttachGlyphSitsInsideTheFieldsStartAndMicAndSendKeepTheirPlaces() {
        onMain {
            val plain = rig(target, cap = null)
            val with = rig(target, cap = CAP)
            val clip = with.attach.button
            assertEquals(View.VISIBLE, clip.visibility)
            assertEquals(px(BOX_DP), clip.width)
            assertTrue("the glyph is at the field's start", clip.left < px(BOX_DP))
            assertEquals(target.getString(R.string.app_assistant_attach), clip.contentDescription)
            assertEquals("attach first in the focus order", clip.id, with.entry.input.accessibilityTraversalAfter)
            assertEquals(px(FIELD_DP), with.entry.height)
            assertEquals(boundsOf(trailing(plain)), boundsOf(trailing(with)))
            assertTrue("the hint starts after the glyph", with.entry.input.paddingStart >= clip.right)
            assertNull("no server cap: no glyph, the field as before", plain.attach.button.parent)
            assertEquals(View.GONE, plain.attach.row.visibility)
            shot(with, "idle")
        }
        dark { shot(rig(it, cap = CAP), "idle-dark") }
    }

    @Test
    fun aPickedFileIsAChipInARowAtTheFieldsTopAndTheTextRowKeepsItsPlace() {
        val uri = providerFile("IMG_4021.jpg", PHOTO_BYTES)
        onMain {
            val composer = rig(target, cap = CAP)
            val sendBottom = fromBottom(composer)
            val file = readPick(target.contentResolver, uri)
            assertEquals("IMG_4021.jpg", file?.name)
            assertEquals(PHOTO_BYTES.toLong(), file?.size)
            assertEquals("image/jpeg", file?.mime)
            composer.picked(file)
            layout(composer.view)
            assertEquals(1, chipsOf(composer).childCount)
            assertEquals(px(FIELD_DP + ROW_DP), composer.entry.height)
            assertEquals(px(ROW_DP), composer.attach.row.height)
            assertEquals(sendBottom, fromBottom(composer))
            val size = Formatter.formatShortFileSize(target, PHOTO_BYTES.toLong())
            val chip = pillOf(composer, 0)
            val named = target.getString(R.string.app_assistant_attach_chip, "IMG_4021.jpg", size)
            assertEquals(named, chip.contentDescription)
            assertEquals(px(CHIP_DP), chip.height)
            shot(composer, "chip")
        }
        dark {
            val composer = rig(it, cap = CAP)
            composer.picked(readPick(it.contentResolver, uri))
            shot(composer, "chip-dark")
        }
    }

    @Test
    fun theSameFileTwiceIsOneChipAndALongNameIsCutInTheMiddleInARowThatScrolls() {
        val photo = providerFile("IMG_4021.jpg", PHOTO_BYTES)
        val long = providerFile(LONG_NAME, SMALL_BYTES)
        onMain {
            val composer = rig(target, cap = CAP)
            composer.picked(readPick(target.contentResolver, photo))
            composer.picked(readPick(target.contentResolver, photo))
            assertEquals(1, composer.pending.size)
            composer.picked(readPick(target.contentResolver, long))
            composer.picked(readPick(target.contentResolver, providerFile("notes.txt", SMALL_BYTES)))
            layout(composer.view)
            assertEquals(3, chipsOf(composer).childCount)
            assertEquals("one row, never wrapped", px(ROW_DP), composer.attach.row.height)
            assertTrue("wider than the field: it scrolls", chipsOf(composer).width > composer.attach.row.width)
            val screen = target.resources.displayMetrics.widthPixels
            (0 until chipsOf(composer).childCount).forEach {
                assertTrue("chip $it at most 57 % of the screen", pillOf(composer, it).width <= screen * MAX_SHARE)
            }
            val name = pillOf(composer, 1).getChildAt(0) as TextView
            assertEquals(1, name.lineCount)
            assertTrue("the ending stays", name.layout.getEllipsisCount(0) > 0)
            shot(composer, "chips")
        }
    }

    @Test
    fun theXRemovesTheChipOverA48DpTargetAndTheFieldIsBackTo56Dp() {
        val uri = providerFile("IMG_4021.jpg", PHOTO_BYTES)
        onMain {
            val composer = rig(target, cap = CAP)
            composer.picked(readPick(target.contentResolver, uri))
            layout(composer.view)
            val cell = chipsOf(composer).getChildAt(0) as ViewGroup
            val x = pillOf(composer, 0).getChildAt(pillOf(composer, 0).childCount - 1)
            assertEquals(target.getString(R.string.app_assistant_attach_remove, "IMG_4021.jpg"), x.contentDescription)
            val hit = checkNotNull(cell.touchDelegate).touchDelegateInfo.getRegionAt(0).bounds
            assertTrue("x target at least 48 dp wide", hit.width() >= px(BOX_DP) - 1)
            assertTrue("x target at least 48 dp high", hit.height() >= px(BOX_DP) - 1)
            x.performClick()
            layout(composer.view)
            assertTrue(composer.pending.isEmpty())
            assertEquals(View.GONE, composer.attach.row.visibility)
            assertEquals(px(FIELD_DP), composer.entry.height)
        }
    }

    @Test
    fun aFileOverTheCapAddsNoChipAndTheOneLineNamesTheCapAs500Mb() {
        onMain {
            assertEquals("the platform's decimal formatter", "524 MB", Formatter.formatShortFileSize(target, CAP))
            assertEquals("500 MB", capText(target, CAP))
            val composer = rig(target, cap = CAP)
            composer.picked(PendingFile("content://test/big", "film.mp4", CAP + 1, "video/mp4"))
            layout(composer.view)
            assertTrue(composer.pending.isEmpty())
            val line = noticeOf(composer)
            assertEquals(View.VISIBLE, line.visibility)
            assertEquals(target.getString(R.string.app_assistant_file_too_large, "500 MB"), line.text.toString())
            assertEquals(KitStyle(target).muted, line.currentTextColor)
            shot(composer, "too-large")
            composer.clear()
            assertEquals("a sent text takes the line with it", View.GONE, noticeOf(composer).visibility)
            composer.picked(PendingFile("content://test/big", "film.mp4", CAP + 1, "video/mp4"))
            composer.picked(PendingFile("content://test/small", "a.txt", null, "text/plain"))
            assertEquals(View.GONE, noticeOf(composer).visibility)
            layout(composer.view)
            assertEquals("an unknown size: the name and the x only", 2, pillOf(composer, 0).childCount)
            assertEquals("a.txt", pillOf(composer, 0).contentDescription)
        }
    }

    @Test
    fun offlineTheGlyphIsDimAndDeadAndThePendingChipsStayWithAWorkingX() {
        val uri = providerFile("IMG_4021.jpg", PHOTO_BYTES)
        onMain {
            val composer = rig(target, cap = CAP)
            composer.picked(readPick(target.contentResolver, uri))
            composer.show(ui(cap = CAP, offline = true), sendable = false)
            layout(composer.view)
            val clip = composer.attach.button
            assertFalse(clip.isEnabled)
            assertEquals(AssistantGeometry.SEND_DISABLED_PERCENT / FULL, clip.alpha, ALPHA_TOLERANCE)
            assertEquals(1, composer.pending.size)
            shot(composer, "offline")
            val x = pillOf(composer, 0).getChildAt(pillOf(composer, 0).childCount - 1)
            x.performClick()
            assertTrue(composer.pending.isEmpty())
            composer.show(ui(cap = CAP).copy(writable = false), sendable = false)
            assertFalse("an agent this phone cannot write to: dead too", clip.isEnabled)
            assertEquals(AssistantGeometry.SEND_DISABLED_PERCENT / FULL, clip.alpha, ALPHA_TOLERANCE)
        }
    }

    @Test
    fun theWiredPageAsksTheOwnerForTheOpenDocumentPickerOfAnyFile() {
        val uri = providerFile("IMG_4021.jpg", PHOTO_BYTES)
        onMain {
            val screen = AssistantPage.create(target, KitStyle(target), silentHost())
            var asked: Intent? = null
            screen.onAttach = { asked = it }
            screen.render(facts(CAP))
            layoutPage(screen.root)
            val found = ArrayList<View>()
            screen.root.findViewsWithText(
                found,
                target.getString(R.string.app_assistant_attach),
                View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION,
            )
            found.single().performClick()
            val intent = checkNotNull(asked)
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
            assertEquals("*/*", intent.type)
            assertTrue(Intent.CATEGORY_OPENABLE in intent.categories.orEmpty())
            screen.picked(uri)
            layoutPage(screen.root)
            encode(screen.root, "page", scale = PAGE_SCALE)
        }
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    /** [block] in the dark theme, on the main thread. */
    private fun dark(block: (Context) -> Unit) {
        val config = Configuration(target.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        val night = ContextThemeWrapper(target.createConfigurationContext(config), R.style.Theme_Wayfinch)
        onMain { block(night) }
    }

    private fun ui(
        cap: Long?,
        offline: Boolean = false,
    ) = AssistantChatUi(emptyList(), emptyList(), 0, offline, true, false, false, uploadCap = cap)

    private fun facts(cap: Long): AssistantFacts {
        val chat = ChatView.of(ChatBook(), LinkAgents(lanes = listOf("assistant"), maxUpload = cap), false)
        return AssistantFacts(chat, ConversationState(link = LinkStatus(connected = true)), true)
    }

    /** The real composer with the mic bound (a recorder and a permission port that do nothing), shown with [cap]. */
    private fun rig(
        context: Context,
        cap: Long?,
    ): AssistantComposer {
        val style = KitStyle(context)
        val composer = AssistantComposer(context, style, AssistantViews(context, style))
        val speech = NativeAiSpeech { emptyFlow() }
        val recorder = proxy(DictationRecorder::class.java)
        val ports = DictationPorts(recorder, speech, ask(), EditTextField(composer.entry.input))
        composer.bind(PhoneDictation(ports, NativeAiEnv({ System.currentTimeMillis() }), scope))
        composer.show(ui(cap), sendable = false)
        layout(composer.view)
        return composer
    }

    /** An interface with every call answered by nothing (a recorder that never records). */
    private fun <T> proxy(type: Class<T>): T =
        type.cast(
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(type)) { _, call, _ ->
                if (call.returnType == kotlinx.coroutines.flow.Flow::class.java) emptyFlow<ByteArray>() else null
            },
        )

    /** A permission port that has the microphone and asks nothing. */
    private fun ask(): AskPort =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AskPort::class.java)) { _, call, _ ->
            when (call.returnType) {
                java.lang.Boolean.TYPE -> call.name == "granted"
                String::class.java -> "app.example"
                else -> null
            }
        } as AskPort

    private fun silentHost(): AssistantHost =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AssistantHost::class.java)) { _, call, _ ->
            if (call.returnType == java.lang.Boolean.TYPE) false else null
        } as AssistantHost

    /** A file of [bytes] under the debug FileProvider's cache path, as a content uri with its provider metadata. */
    private fun providerFile(
        name: String,
        bytes: Int,
    ): android.net.Uri {
        val dir = File(target.cacheDir, "logs").apply { mkdirs() }
        val file = File(dir, name)
        file.writeBytes(ByteArray(bytes))
        made += file
        return FileProvider.getUriForFile(target, "${target.packageName}.logexport", file)
    }

    private fun trailing(composer: AssistantComposer): View = checkNotNull(composer.entry.trailing)

    /** Where the mic and Send group ends, from the field's bottom (in the field's own coordinates). */
    private fun fromBottom(composer: AssistantComposer): Int {
        val rect = Rect(0, 0, trailing(composer).width, trailing(composer).height)
        composer.entry.offsetDescendantRectToMyCoords(trailing(composer), rect)
        return composer.entry.height - rect.bottom
    }

    private fun boundsOf(view: View): List<Int> = listOf(view.left, view.top, view.right, view.bottom)

    private fun chipsOf(composer: AssistantComposer): LinearLayout =
        (composer.attach.row as HorizontalScrollView).getChildAt(0) as LinearLayout

    private fun pillOf(
        composer: AssistantComposer,
        index: Int,
    ): LinearLayout = (chipsOf(composer).getChildAt(index) as ViewGroup).getChildAt(0) as LinearLayout

    private fun noticeOf(composer: AssistantComposer): TextView = (composer.view as ViewGroup).getChildAt(0) as TextView

    private fun px(dp: Int): Int = KitStyle(target).px(dp)

    private fun layout(view: View) {
        val width = px(WIDTH_DP)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun layoutPage(view: View) {
        val metrics = target.resources.displayMetrics
        view.measure(
            View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun shot(
        composer: AssistantComposer,
        state: String,
    ) {
        layout(composer.view)
        encode(composer.view, state, scale = 1f)
    }

    /** [view] over the page's `background`, scaled by [scale], as a PNG in base64 lines tagged with [state]. */
    private fun encode(
        view: View,
        state: String,
        scale: Float,
    ) = logShot(view, TAG, state, scale)

    private companion object {
        private const val TAG = "att5-shot"
        private const val CAP = 524_288_000L
        private const val PHOTO_BYTES = 4_200_000
        private const val SMALL_BYTES = 2_048
        private const val LONG_NAME = "Quarterly-report-of-the-north-east-region-with-all-appendices-2026-v12.pdf"
        private const val WIDTH_DP = 412
        private const val FIELD_DP = 56
        private const val ROW_DP = 48
        private const val CHIP_DP = 32
        private const val BOX_DP = 48
        private const val MAX_SHARE = 0.57f
        private const val PAGE_SCALE = 0.5f
        private const val FULL = 100f
        private const val ALPHA_TOLERANCE = 0.01f
    }
}
