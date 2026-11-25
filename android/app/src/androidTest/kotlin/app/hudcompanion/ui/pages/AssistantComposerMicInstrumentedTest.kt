// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import android.view.View
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conversation.ChatView
import app.hudcompanion.conversation.ConversationState
import app.hudcompanion.conversation.DictationField
import app.hudcompanion.conversation.DictationPorts
import app.hudcompanion.conversation.EditTextField
import app.hudcompanion.conversation.MicOwner
import app.hudcompanion.conversation.NativeAiEnv
import app.hudcompanion.conversation.NativeAiSpeech
import app.hudcompanion.conversation.PhoneDictation
import app.hudcompanion.conversation.SttEvent
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.weather.AskPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy

/**
 * The composer's mic on the device (emulator, no glasses, no real microphone, no Soniox): the real composer views
 * bound to a real dictation with a fake recorder, speech source and permission port. Idle = the mic left of Send inside
 * the field; listening = filled, the field's accent edge, `Stop listening`; refused = one red line; an error = one
 * short line; the glasses holding the voice = the dim mic with no line, his tap gives the one short line; offline = dim
 * and dead. The field is filled with `surface` over the page's `background`. The wired page: the whole Assistant tab
 * with the mic bound through `AssistantScreen.dictate`, idle and online, and its stop callback ending a running
 * dictation. Each state is drawn to a cropped bitmap and logged as PNG lines tagged `dict3-shot` for the UI-5 sheet.
 */
class AssistantComposerMicInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val words = Channel<SttEvent>(Channel.UNLIMITED)
    private val dim = AssistantGeometry.SEND_DISABLED_PERCENT / FULL

    @After
    fun stopScope() = scope.cancel()

    @Test
    fun idleShowsTheOutlineMicLeftOfSendInsideTheField() {
        onMain {
            val (composer, _) = rig()
            val mic = micOf(composer)
            val send = sendOf(composer)
            assertEquals(View.VISIBLE, mic.visibility)
            assertTrue("mic left of Send", mic.right <= send.left)
            assertTrue("both inside the field", send.right <= composer.entry.width)
            assertEquals(target.getString(R.string.app_assistant_mic), mic.contentDescription)
            assertEquals(mic.id, send.accessibilityTraversalAfter)
            assertEquals(composer.chip.id, mic.accessibilityTraversalAfter)
            assertEquals(View.GONE, noticeOf(composer).visibility)
            val style = KitStyle(target)
            val box = drawn(composer.entry)
            val inside = box.getPixel((FILL_X_DP * density()).toInt(), box.height / 2)
            assertEquals("the field is filled with the surface token", style.surface, inside)
            assertTrue("the fill differs from the page behind it", style.surface != style.background)
            shot(composer, "idle")
        }
    }

    @Test
    fun aTapListensWithTheFilledMicAndASecondTapIsIdleAgain() {
        onMain {
            val (composer, _) = rig()
            micOf(composer).performClick()
            assertEquals(target.getString(R.string.app_assistant_mic_stop), micOf(composer).contentDescription)
            assertEquals(View.GONE, noticeOf(composer).visibility)
            shot(composer, "listening")
            micOf(composer).performClick()
            assertEquals(target.getString(R.string.app_assistant_mic), micOf(composer).contentDescription)
        }
    }

    @Test
    fun aRefusedPermissionShowsTheRedMicAndOneShortLine() {
        onMain {
            val (composer, _) = rig(ask = FakeAsk(granted = false, asked = true))
            micOf(composer).performClick()
            val line = noticeOf(composer)
            assertEquals(View.VISIBLE, line.visibility)
            assertEquals(target.getString(R.string.app_assistant_mic_denied), line.text.toString())
            assertEquals(KitStyle(target).critical, line.currentTextColor)
            shot(composer, "denied")
        }
    }

    @Test
    fun anErrorAndTheGlassesHoldingTheVoiceEachShowOneShortLine() {
        lateinit var failing: AssistantComposer
        onMain {
            failing = rig(speech = NativeAiSpeech { emptyFlow() }).first
            micOf(failing).performClick()
        }
        Thread.sleep(WAIT_MS)
        onMain {
            assertEquals(target.getString(R.string.app_assistant_voice_unavailable), noticeOf(failing).text.toString())
            assertEquals(target.getString(R.string.app_assistant_mic), micOf(failing).contentDescription)
            shot(failing, "error")
            val (composer, env) = rig()
            env.mic.acquire(MicOwner.NATIVE_AI)
            micOf(composer).performClick()
            assertEquals(target.getString(R.string.app_assistant_voice_busy), noticeOf(composer).text.toString())
            shot(composer, "busy")
        }
    }

    @Test
    fun whileTheGlassesHoldTheVoiceTheMicIsDimWithNoLineAndATapGivesTheOneShortLine() {
        onMain {
            val (composer, env) = rig()
            val mic = micOf(composer)
            assertTrue(env.mic.acquire(MicOwner.NATIVE_AI))
            assertEquals("dim: the disabled opacity", dim, mic.alpha, ALPHA_TOLERANCE)
            assertTrue("a dim held mic still takes his tap", mic.isEnabled)
            assertEquals("no hint line while the glasses hold the voice", View.GONE, noticeOf(composer).visibility)
            assertEquals(target.getString(R.string.app_assistant_mic), mic.contentDescription)
            shot(composer, "held")
            mic.performClick()
            assertEquals(target.getString(R.string.app_assistant_voice_busy), noticeOf(composer).text.toString())
            assertEquals(View.VISIBLE, noticeOf(composer).visibility)
            assertEquals("still dim after his tap", dim, mic.alpha, ALPHA_TOLERANCE)
            env.mic.release(MicOwner.NATIVE_AI)
            assertEquals("full strength once the turn ends", 1f, mic.alpha, ALPHA_TOLERANCE)
            assertEquals(View.GONE, noticeOf(composer).visibility)
        }
    }

    @Test
    fun offlineTheMicIsDimAndATapStartsNothing() {
        onMain {
            val (composer, _) = rig(offline = true)
            val mic = micOf(composer)
            assertFalse(mic.isEnabled)
            mic.performClick()
            assertEquals(target.getString(R.string.app_assistant_mic), mic.contentDescription)
            shot(composer, "offline")
        }
    }

    @Test
    fun theWiredPageShowsTheIdleMicAndLeavingItReleasesARunningDictation() {
        onMain {
            val screen = AssistantPage.create(target, KitStyle(target), silentHost())
            val env = NativeAiEnv({ System.currentTimeMillis() })
            lateinit var phone: PhoneDictation
            screen.dictate { input ->
                val ask = FakeAsk(granted = true, asked = false)
                val ports = DictationPorts(FakeRecorder(), streaming(), ask, EditTextField(input))
                PhoneDictation(ports, env, scope).also { phone = it }
            }
            screen.render(AssistantFacts(ChatView(), ConversationState(link = LinkStatus(connected = true)), true))
            val metrics = target.resources.displayMetrics
            screen.root.measure(
                View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY),
            )
            screen.root.layout(0, 0, screen.root.measuredWidth, screen.root.measuredHeight)
            val found = ArrayList<View>()
            val idleName = target.getString(R.string.app_assistant_mic)
            screen.root.findViewsWithText(found, idleName, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            val mic = found.single()
            assertEquals(View.VISIBLE, mic.visibility)
            assertTrue("online and writable: the mic takes a tap", mic.isEnabled)
            encode(screen.root, "page")
            mic.performClick()
            assertTrue(phone.listening)
            screen.away()
            assertFalse("the stop callback ends the dictation in that call", phone.listening)
            assertEquals(null, env.mic.holder)
        }
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    /** The page's owner with nothing behind it: nothing is sent, nothing is stored. */
    private fun silentHost(): AssistantHost =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AssistantHost::class.java)) { _, call, _ ->
            if (call.returnType == java.lang.Boolean.TYPE) false else null
        } as AssistantHost

    private fun rig(
        ask: AskPort = FakeAsk(granted = true, asked = false),
        speech: NativeAiSpeech = streaming(),
        offline: Boolean = false,
    ): Pair<AssistantComposer, NativeAiEnv> {
        val style = KitStyle(target)
        val composer = AssistantComposer(target, style, AssistantViews(target, style))
        val env = NativeAiEnv({ System.currentTimeMillis() })
        val field: DictationField = EditTextField(composer.entry.input)
        val ports = DictationPorts(FakeRecorder(), speech, ask, field)
        ports.ready = { !offline }
        composer.bind(PhoneDictation(ports, env, scope))
        composer.show(AssistantChatUi(emptyList(), emptyList(), 0, offline, true, false, false), sendable = false)
        layout(composer.view)
        return composer to env
    }

    private fun streaming() =
        NativeAiSpeech { audio ->
            channelFlow {
                launch { audio.collect { } }
                for (event in words) send(event)
            }
        }

    private fun micOf(composer: AssistantComposer): View = composer.entry.trailingChild(0)

    private fun sendOf(composer: AssistantComposer): View = composer.entry.trailingChild(1)

    private fun noticeOf(composer: AssistantComposer): TextView =
        (composer.view as android.view.ViewGroup).getChildAt(0) as TextView

    private fun app.hudcompanion.shell.kit.KitField.trailingChild(i: Int): View =
        checkNotNull(trailing as? android.view.ViewGroup).getChildAt(i)

    private fun layout(view: View) {
        val width = (WIDTH_DP * target.resources.displayMetrics.density).toInt()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    /** The composer alone as a PNG in base64 logcat lines (a small crop: a full screen loses chunks in logcat). */
    private fun shot(
        composer: AssistantComposer,
        state: String,
    ) {
        val view = composer.view
        layout(view)
        encode(view, state)
    }

    private fun density(): Float = target.resources.displayMetrics.density

    /** [view] as it is laid out now, drawn over the page's `background` (the window colour behind the chat). */
    private fun drawn(view: View): Bitmap {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(KitStyle(target).background)
        view.draw(Canvas(bitmap))
        return bitmap
    }

    /** [view] as it is laid out now, as a PNG in base64 logcat lines tagged with [state]. */
    private fun encode(
        view: View,
        state: String,
    ) {
        val bitmap = drawn(view)
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        val text = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        val parts = text.chunked(CHUNK)
        // stdout lands in logcat (System.out) as the T1374SHOT shots do; the platform logger is the app logger's only
        parts.forEachIndexed { i, part -> println("$TAG: $state ${i + 1}/${parts.size} $part") }
    }

    private companion object {
        const val TAG = "dict3-shot"
        const val WAIT_MS = 300L
        const val WIDTH_DP = 412
        const val CHUNK = 3000
        const val PNG_QUALITY = 100
        private const val FULL = 100f
        private const val FILL_X_DP = 6f
        private const val ALPHA_TOLERANCE = 0.01f
    }
}
