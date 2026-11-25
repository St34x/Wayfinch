// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.hermeslink.link.ReplyChannels
import app.hudcompanion.kit.KitPages
import app.hudcompanion.kit.KitRig
import app.hudcompanion.kit.all
import app.hudcompanion.protocol.generated.ReplyChannelChannelsItem
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import java.io.ByteArrayOutputStream

/**
 * RC-3b on the emulator: the Settings page's own sections (`SettingsPage.sections`, the real Voice row, the real
 * `Replies` row and sheet) over a fake reply-channel lane whose state the test moves the way the server's
 * `reply.channel` frames do. Taps are real; the sheet is found in the accessibility tree of the window in front.
 */
class RepliesRowInstrumentedTest {
    private class Lane : RepliesLane {
        val flow = MutableStateFlow(ReplyChannels())
        val sent = mutableListOf<String>()

        override val state: StateFlow<ReplyChannels> get() = flow

        override fun set(platform: String) {
            sent += platform
        }
    }

    private val display = DisplayRig()
    private val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val pages = KitPages(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val lane = Lane()
    private val offered =
        listOf(ReplyChannelChannelsItem("telegram", "Telegram"), ReplyChannelChannelsItem("slack", "Slack"))
    private val replies = target.getString(R.string.app_replies_title)
    private val app = target.getString(R.string.app_replies_app)

    private fun state(
        current: String,
        live: Boolean = true,
    ) = ReplyChannels(current, offered, live)

    private fun page(): PageFrame {
        val model = RepliesModel(app, { lane }, CoroutineScope(Dispatchers.Main), Dispatchers.Default)
        val (_, frame) =
            pages.show(Viewport.REFERENCE) { activity, style ->
                PageFrame(activity, style, target.getString(R.string.app_settings_title)).also {
                    it.addSettings(SettingsPage.sections(activity, style, settingsStore(activity), {}, model))
                }
            }
        return frame
    }

    private fun rows(page: PageFrame): List<ListRow> = page.all<ListRow>()

    private fun row(
        page: PageFrame,
        title: String,
    ): ListRow = rows(page).single { it.titleView.text.toString() == title }

    private fun tap(row: ListRow) {
        instrumentation.runOnMainSync { row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true) }
        Thread.sleep(SETTLE_MS)
        pages.tap(row, row.width / row.resources.displayMetrics.density / 2f)
        Thread.sleep(SETTLE_MS)
    }

    private fun move(next: ReplyChannels) {
        pages.change { lane.flow.value = next }
        Thread.sleep(SETTLE_MS)
    }

    private fun node(text: String): AccessibilityNodeInfo? =
        instrumentation.uiAutomation.rootInActiveWindow
            ?.findAccessibilityNodeInfosByText(text)
            ?.firstOrNull { it.text?.toString() == text }

    private fun boundsOf(text: String): Rect =
        Rect().also { checkNotNull(node(text)) { "no '$text' in the window in front" }.getBoundsInScreen(it) }

    private fun tapNode(text: String) {
        val bounds = boundsOf(text)
        display.shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
        Thread.sleep(SETTLE_MS)
    }

    private fun centreY(text: String): Int = boundsOf(text).centerY()

    private fun centreOf(node: AccessibilityNodeInfo): Int = Rect().also { node.getBoundsInScreen(it) }.centerY()

    /** The screen at half size as base64 chunks in logcat (`T1380SHOT <name> <i> <chunk>`): the UI-5 sheet's input. */
    private fun shoot(name: String) {
        val full = pages.screenshot()
        val half = Bitmap.createScaledBitmap(full, full.width / 2, full.height / 2, true)
        val png = ByteArrayOutputStream().also { half.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val text = Base64.encodeToString(png, Base64.NO_WRAP)
        text.chunked(CHUNK).forEachIndexed { i, part -> println("$SHOT_TAG $name $i $part") }
        println("$SHOT_TAG $name end ${text.length}")
    }

    private fun marked(node: AccessibilityNodeInfo): List<Int> {
        val own = if (node.isCheckable && node.isChecked) listOf(centreOf(node)) else emptyList()
        return own + (0 until node.childCount).flatMap { i -> node.getChild(i)?.let { marked(it) }.orEmpty() }
    }

    private fun markedCentreY(): List<Int> =
        instrumentation.uiAutomation.rootInActiveWindow
            ?.let { marked(it) }
            .orEmpty()

    @Test
    fun theRepliesRowStandsBelowVoiceAndShowsAppForGlasses() {
        lane.flow.value = state("glasses")
        val page = page()
        Thread.sleep(SETTLE_MS)
        val all = rows(page).map { it.titleView.text.toString() }
        val voice = target.getString(R.string.app_settings_voice)
        assertEquals("Replies is the row right below Voice: $all", all.indexOf(voice) + 1, all.indexOf(replies))
        val replyRow = row(page, replies)
        assertEquals(app, replyRow.value.toString())
        assertTrue("the row is usable on a live link", replyRow.isEnabled)
        assertNotNull("a value row has a chevron", replyRow.chevronView)
        shoot("rc3b-settings-replies")
    }

    @Test
    fun aPickSendsTheSetClosesTheSheetAndTheRowChangesOnlyOnTheConfirmingFrame() {
        lane.flow.value = state("glasses")
        val page = page()
        val replyRow = row(page, replies)
        tap(replyRow)
        for (word in listOf(app, "Telegram", "Slack")) assertNotNull("the sheet offers $word", node(word))
        assertTrue("App is above Telegram, Telegram above Slack", centreY(app) < centreY("Telegram"))
        assertTrue(centreY("Telegram") < centreY("Slack"))
        val marks = markedCentreY()
        assertEquals("one marked row", 1, marks.size)
        assertEquals("the current channel is the marked row", centreY(app).toDouble(), marks.single().toDouble(), 2.0)
        shoot("rc3b-replies-sheet")
        tapNode("Telegram")
        assertEquals(listOf("telegram"), lane.sent)
        assertNull("the sheet closed", node("Slack"))
        assertEquals("no confirming frame yet: the row is as before", app, replyRow.value.toString())
        move(state("telegram"))
        assertEquals("Telegram", replyRow.value.toString())
    }

    @Test
    fun theRepliesRowIsDisabledWithoutALiveReplyChannelAndKeepsTheLastValue() {
        val page = page()
        val replyRow = row(page, replies)
        assertFalse("no reply.channel yet: disabled", replyRow.isEnabled)
        assertEquals("no value before the first", "", replyRow.value.toString())
        tap(replyRow)
        assertNull("a disabled row opens nothing", node("Slack"))
        move(state("telegram"))
        assertTrue("live: usable", replyRow.isEnabled)
        assertEquals("Telegram", replyRow.value.toString())
        move(state("telegram", live = false))
        assertFalse("the link is gone: disabled", replyRow.isEnabled)
        assertEquals("the last value of this app run stays", "Telegram", replyRow.value.toString())
        tap(replyRow)
        assertNull("still opens nothing", node("Slack"))
        assertTrue(lane.sent.isEmpty())
    }

    @Test
    fun aRefusalKeepsTheValueAndBackChangesNothing() {
        lane.flow.value = state("glasses")
        val page = page()
        val replyRow = row(page, replies)
        tap(replyRow)
        tapNode("Slack")
        assertEquals(listOf("slack"), lane.sent)
        move(state("glasses")) // the server's refusal brings the unchanged state
        assertEquals("a refusal keeps the old value", app, replyRow.value.toString())
        tap(replyRow)
        assertNotNull(node("Telegram"))
        display.shell("input keyevent KEYCODE_BACK")
        Thread.sleep(SETTLE_MS)
        assertNull("Back closed the sheet", node("Telegram"))
        assertEquals("Back sent nothing", listOf("slack"), lane.sent)
        assertEquals(app, replyRow.value.toString())
    }

    private companion object {
        private const val SETTLE_MS = 800L
        private const val SHOT_TAG = "T1380SHOT"
        private const val CHUNK = 3000
    }
}
