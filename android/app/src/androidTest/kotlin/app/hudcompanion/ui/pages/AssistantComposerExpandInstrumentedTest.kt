// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import android.view.View
import androidx.core.widget.doAfterTextChanged
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.Stage
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conversation.DictationPorts
import app.hudcompanion.conversation.EditTextField
import app.hudcompanion.conversation.EditorFront
import app.hudcompanion.conversation.NativeAiEnv
import app.hudcompanion.conversation.NativeAiSpeech
import app.hudcompanion.conversation.PhoneDictation
import app.hudcompanion.conversation.SttEvent
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.kit.KitChecks
import app.hudcompanion.shell.kit.KitField
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.ui.AgentChipLoopRig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import java.io.ByteArrayOutputStream

/**
 * The message field's height rule on the device (emulator, no glasses, no link, no keyboard: the room is the number the
 * spec's reference phone has between the app bar and the keyboard): the real composer views, measured as the page does.
 * Then the real Assistant page of the shell over a fake owner with a dictation on a fake recorder and speech port: the
 * words in the compact field and through the editor, Home and back, and the field's token fill in light and dark with
 * whole-page shots tagged `ce-shot` for the UI-5 sheet. COMPOSER-EXPAND spec sections 3 and 11.
 */
class AssistantComposerExpandInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val settings = ComposerLimits.store(target)
    private val before = ComposerLimits.read(settings)
    private val display = DisplayRig()
    private val page = AgentChipLoopRig(display)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val words = Channel<SttEvent>(Channel.UNLIMITED)
    private var sessions = 0

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(page.shell.kit)

    @After
    fun restore() {
        settings.set(SettingKeys.UI_COMPOSER_MAX_LINES, before.maxLines)
        settings.set(SettingKeys.UI_COMPOSER_MAX_SHARE, before.maxShare)
        settings.set(SettingKeys.UI_COMPOSER_EXPAND, before.expand)
        EditorFront.open = false
        scope.cancel()
    }

    private fun onRig(block: (AssistantComposerExpandRig) -> Unit) =
        instrumentation.runOnMainSync { block(AssistantComposerExpandRig(target)) }

    private fun glyph(rig: AssistantComposerExpandRig): View? =
        rig.expandButton(target.getString(R.string.app_assistant_expand))

    private fun fieldDp(rig: AssistantComposerExpandRig): Int = rig.dp(rig.composer.entry.height)

    @Test
    fun aOneLineTextIsFiftySixDpWithNoGlyph() =
        onRig { rig ->
            settings.set(SettingKeys.UI_COMPOSER_MAX_LINES, 6)
            rig.type(1)
            rig.settle()
            assertEquals(56, fieldDp(rig))
            assertTrue("no glyph for one line", glyph(rig)?.visibility != View.VISIBLE)
        }

    @Test
    fun twoToSixLinesGrowTwentyFourDpEachAndTheControlsKeepTheirOffsetFromTheBottom() =
        onRig { rig ->
            rig.type(2)
            rig.settle()
            val trailing = checkNotNull(rig.composer.entry.trailing)
            val fromBottom = rig.composer.entry.height - trailing.bottom
            (2..6).forEach { lines ->
                rig.type(lines)
                rig.settle()
                assertEquals("$lines lines: lines x 24 + 32", lines * 24 + 32, fieldDp(rig))
                val away = rig.composer.entry.height - trailing.bottom
                assertEquals("$lines lines: the controls stay at the bottom row", fromBottom, away)
                assertFalse("under the cap there is no glyph", glyph(rig)?.visibility == View.VISIBLE)
            }
        }

    @Test
    fun pastTheCapTheFieldStaysAtOneHundredSeventySixDpAndTheGlyphShows() =
        onRig { rig ->
            settings.set(SettingKeys.UI_COMPOSER_MAX_LINES, 6)
            settings.set(SettingKeys.UI_COMPOSER_MAX_SHARE, 50)
            listOf(7, 12, 40).forEach { lines ->
                rig.type(lines)
                rig.settle()
                assertEquals("$lines lines", 176, fieldDp(rig))
            }
            val button = checkNotNull(glyph(rig))
            assertEquals(View.VISIBLE, button.visibility)
            assertEquals("a 48 dp target", 48, rig.dp(button.width))
            assertEquals("its right edge is the field's right edge", (button.parent as View).width, button.right)
            assertEquals("at the text region's top", 0, button.top)
        }

    @Test
    fun theLineCapIsASettingAndAppliesWithoutARestart() =
        onRig { rig ->
            settings.set(SettingKeys.UI_COMPOSER_MAX_SHARE, 0)
            rig.type(20)
            listOf(3 to 108, 4 to 128, 8 to 224, 12 to 320).forEach { (lines, dp) ->
                settings.set(SettingKeys.UI_COMPOSER_MAX_LINES, lines)
                rig.settle()
                assertEquals("cap $lines", dp, fieldDp(rig))
            }
            settings.set(SettingKeys.UI_COMPOSER_MAX_LINES, 0)
            rig.settle(roomDp = KEYBOARD_DOWN_ROOM_DP) // 20 lines do not fit the 519 dp of the keyboard-up room
            assertEquals("no cap: 20 lines grow as in build 6591", 20 * 24 + 32, fieldDp(rig))
            assertNull("no cap, nothing hidden: no glyph", glyph(rig)?.takeIf { it.visibility == View.VISIBLE })
        }

    @Test
    fun theShareRuleLowersTheCapOnASmallPhone() =
        onRig { rig ->
            settings.set(SettingKeys.UI_COMPOSER_MAX_LINES, 6)
            settings.set(SettingKeys.UI_COMPOSER_MAX_SHARE, 50)
            rig.type(20)
            rig.settle(widthDp = 360, roomDp = 362)
            assertEquals("the small phone, one agent: 5 lines", 152, fieldDp(rig))
        }

    @Test
    fun withTheEditorOffThereIsNoGlyphAndTheFieldStillStopsAtItsCap() =
        onRig { rig ->
            settings.set(SettingKeys.UI_COMPOSER_EXPAND, false)
            settings.set(SettingKeys.UI_COMPOSER_MAX_LINES, 6)
            rig.type(20)
            rig.settle()
            assertEquals(176, fieldDp(rig))
            assertTrue(glyph(rig)?.visibility != View.VISIBLE)
        }

    @Test
    fun theGlyphIsAButtonNamedForItsActionAndFollowsTheFieldInTheFocusOrder() =
        onRig { rig ->
            rig.type(20)
            rig.settle()
            val button = checkNotNull(glyph(rig))
            assertTrue("a button", button.isClickable && button.isFocusable)
            assertEquals("after the field", rig.composer.entry.input.id, button.accessibilityTraversalAfter)
            assertEquals("the agent chip after it", button.id, rig.composer.chip.accessibilityTraversalAfter)
        }

    /** The real Assistant page with a dictation on a fake recorder and speech port, [lines] typed before it listens. */
    private fun listening(lines: Int): Pair<AgentChipLoopRig.Mounted, PhoneDictation> {
        val mounted = page.mount(listOf("home", "second"))
        lateinit var phone: PhoneDictation
        page.shell.onMain {
            mounted.screen.dictate { input ->
                val ask = FakeAsk(granted = true, asked = false)
                val ports = DictationPorts(FakeRecorder(), speech(), ask, EditTextField(input))
                val made = PhoneDictation(ports, NativeAiEnv({ System.currentTimeMillis() }), scope)
                input.doAfterTextChanged { made.edited() } // his edits stop it, as the owner's wiring does
                phone = made
                made
            }
            page.field(mounted.activity).input.apply { setText(List(lines) { "line $it" }.joinToString("\n")) }
        }
        page.shell.settle()
        page.shell.onMain { page.field(mounted.activity).input.let { it.setSelection(it.text.length) } }
        press(mounted, R.string.app_assistant_mic)
        assertTrue("listening", phone.listening)
        return mounted to phone
    }

    /** The speech port: each call is one `voice.session` stream; it hands on what the test sends into [words]. */
    private fun speech() =
        NativeAiSpeech { audio ->
            sessions++
            channelFlow {
                launch { audio.collect { } }
                for (event in words) send(event)
            }
        }

    private fun press(
        mounted: AgentChipLoopRig.Mounted,
        name: Int,
    ) {
        val found = ArrayList<View>()
        page.shell.onMain {
            val content = mounted.activity.findViewById<View>(android.R.id.content)
            content.findViewsWithText(found, target.getString(name), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            checkNotNull(found.firstOrNull { it.isShown }) { "no ${target.getString(name)}" }.performClick()
        }
        page.shell.settle()
    }

    private fun input(mounted: AgentChipLoopRig.Mounted) = page.field(mounted.activity).input

    private fun speak(text: String) {
        words.trySend(SttEvent.Words(text))
        Thread.sleep(WAIT_MS)
        page.shell.settle()
    }

    @Test
    fun wordsSpokenInTheCompactFieldLandAtTheCursorKeptInViewPastTheCapWithTheListeningLook() {
        val (mounted, phone) = listening(LONG)
        val field = page.field(mounted.activity)
        val before = page.shell.onMain { field.input.text.toString() }
        speak("spoken")
        val text = page.shell.onMain { field.input.text.toString() }
        assertTrue("the words at the cursor: $text", text.startsWith(before) && text.endsWith("spoken"))
        assertTrue("still listening", phone.listening)
        assertEquals("the cap holds", 176, page.shell.onMain { Math.round(field.height / density()) })
        val input = field.input
        val y = page.shell.onMain { input.layout.getLineBottom(input.layout.getLineForOffset(input.selectionEnd)) }
        val shownY = y - page.shell.onMain { input.scrollY }
        assertTrue("the insertion point is in view: $shownY", shownY in 0..page.shell.onMain { input.height })
        assertTrue("the glyph shows past the cap", page.shell.onMain { expandShown(mounted) })
        assertTrue("the 2 dp accent edge", page.shell.onMain { field.active })
        assertTrue("the filled mic", page.shell.onMain { micStopShown(mounted) })
    }

    private fun expandShown(mounted: AgentChipLoopRig.Mounted) = shown(mounted, R.string.app_assistant_expand)

    private fun micStopShown(mounted: AgentChipLoopRig.Mounted) = shown(mounted, R.string.app_assistant_mic_stop)

    private fun shown(
        mounted: AgentChipLoopRig.Mounted,
        name: Int,
    ): Boolean {
        val found = ArrayList<View>()
        val content = mounted.activity.findViewById<View>(android.R.id.content)
        content.findViewsWithText(found, target.getString(name), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        return found.any { it.isShown }
    }

    @Test
    fun aDictationRunsOnThroughExpandCollapseAndBackAndSendFromTheEditorSendsTheShownTextAndStopsIt() {
        val (mounted, phone) = listening(LONG)
        val field = page.field(mounted.activity)
        press(mounted, R.string.app_assistant_expand)
        assertTrue(EditorFront.open)
        speak("spoken")
        assertTrue("the words reach the editor's field", page.shell.onMain { field.input.text.endsWith("spoken") })
        assertTrue("the listening look in the editor", page.shell.onMain { field.active && micStopShown(mounted) })
        press(mounted, R.string.app_assistant_collapse)
        assertTrue("collapse does not stop it", phone.listening)
        press(mounted, R.string.app_assistant_expand)
        page.shell.pressBack()
        assertFalse(EditorFront.open)
        assertTrue("Back does not stop it", phone.listening)
        press(mounted, R.string.app_assistant_expand)
        val shownText = page.shell.onMain { field.input.text.toString() }
        val send = page.send(mounted.activity) // the rig reads it on the main thread itself
        page.shell.onMain { send.performClick() }
        page.shell.settle()
        assertEquals("the shown text leaves", listOf(shownText), mounted.owner.sent.map { it.first })
        assertFalse("Send stops it", phone.listening)
        assertEquals("one voice.session all along", 1, sessions)
    }

    @Test
    fun hisOwnTypingInTheEditorStopsTheDictation() {
        val (mounted, phone) = listening(LONG)
        press(mounted, R.string.app_assistant_expand)
        page.shell.onMain { input(mounted).text.append("!") }
        page.shell.settle()
        assertFalse("his edit stops it", phone.listening)
        assertTrue("the editor stays", EditorFront.open)
    }

    @Test
    fun afterHomeAndBackTheEditorAndTheTextAreAsTheyWereAndTheStopCallEndsTheDictation() {
        val (mounted, phone) = listening(LONG)
        press(mounted, R.string.app_assistant_expand)
        val text = page.shell.onMain { input(mounted).text.toString() }
        display.shell("input keyevent KEYCODE_HOME")
        waitFor(mounted, Stage.STOPPED)
        page.shell.onMain { mounted.screen.away() } // what the shell activity's onStop calls on its page
        assertFalse("the dictation stopped", phone.listening)
        val front = Intent(target, mounted.activity.javaClass)
        target.startActivity(front.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        waitFor(mounted, Stage.RESUMED)
        assertTrue("the editor is still open", EditorFront.open)
        val now = page.shell.onMain { input(mounted).text.toString() }
        assertEquals("the text as it was", text, now)
    }

    private fun waitFor(
        mounted: AgentChipLoopRig.Mounted,
        stage: Stage,
    ) {
        repeat(POLLS) { if (page.shell.stage(mounted.activity) != stage) Thread.sleep(POLL_MS) }
        assertEquals(stage, page.shell.stage(mounted.activity))
        page.shell.settle()
    }

    @Test
    fun theCompactFieldAndTheEditorDrawTheTokenFillInLightAndDark() {
        val night = display.shell("cmd uimode night").trim()
        try {
            listOf("no", "yes").forEach { dark ->
                display.shell("cmd uimode night $dark")
                Thread.sleep(NIGHT_MS)
                val mounted = page.mount(listOf("home", "second"))
                val field = page.field(mounted.activity)
                page.shell.onMain { field.input.setText(List(LONG) { "line $it" }.joinToString("\n")) }
                page.shell.settle()
                assertFill(field)
                wholePage(mounted, "compact-$dark")
                press(mounted, R.string.app_assistant_expand)
                assertFill(field)
                assertHairline(field)
                wholePage(mounted, "editor-$dark")
                press(mounted, R.string.app_assistant_collapse)
            }
        } finally {
            display.shell(if (night.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
        }
    }

    private fun assertFill(field: KitField) =
        page.shell.onMain {
            val style = KitStyle(field.context)
            val bitmap = Bitmap.createBitmap(field.width, field.height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(style.background)
            field.draw(Canvas(bitmap))
            val inside = bitmap.getPixel(px(FILL_X_DP), field.height / 2)
            assertEquals("the field fill is the surface token", style.surface, inside)
        }

    /** The editor field keeps the 1 dp `composer_outline` hairline of sheet 2 frame 7 while focused (no accent). */
    private fun assertHairline(field: KitField) {
        val style = KitStyle(field.context)
        assertTrue("the focus stays in the editor's field", page.shell.onMain { field.input.hasFocus() })
        KitChecks.pixelIs(field, EDGE_X_DP, EDGE_Y_DP, style.composerOutline)
        KitChecks.pixelIs(field, INSIDE_X_DP, EDGE_Y_DP, style.surface) // a 2 dp accent edge would cover this pixel
    }

    /** The whole screen at half size as PNG lines tagged `ce-shot` for the UI-5 sheet (println, as the other shots). */
    private fun wholePage(
        mounted: AgentChipLoopRig.Mounted,
        state: String,
    ) = page.shell.onMain {
        val root = mounted.activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width / 2, root.height / 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap).apply { scale(HALF, HALF) }
        root.draw(canvas)
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        val parts = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP).chunked(CHUNK)
        parts.forEachIndexed { i, part -> println("$SHOT_TAG: $state ${i + 1}/${parts.size} $part") }
    }

    private fun density(): Float = target.resources.displayMetrics.density

    private fun px(dp: Int): Int = (dp * density()).toInt()

    private companion object {
        const val LONG = 20
        private const val KEYBOARD_DOWN_ROOM_DP = 731 // spec section 11, item 09: the reference phone, keyboard down
        private const val WAIT_MS = 300L
        private const val POLLS = 50
        private const val POLL_MS = 100L
        private const val NIGHT_MS = 1500L
        private const val FILL_X_DP = 6
        private const val EDGE_X_DP = 0.5f
        private const val INSIDE_X_DP = 1.5f
        private const val EDGE_Y_DP = 28f
        private const val HALF = 0.5f
        private const val PNG_QUALITY = 100
        private const val CHUNK = 3000
        private const val SHOT_TAG = "ce-shot"
    }
}
