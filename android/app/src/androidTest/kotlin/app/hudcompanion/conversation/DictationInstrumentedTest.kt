// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import android.Manifest
import android.content.pm.PackageManager
import android.widget.EditText
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.weather.AskPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

private const val WAIT_MS = 300L
private const val FRAME_BYTES = 320

/**
 * The phone-mic dictation on the device (emulator, no glasses, no real microphone, no Soniox): the installed app asks
 * for `RECORD_AUDIO`; the controller on the main thread with a fake recorder and a
 * fake speech source writes live words into a real `EditText` through [EditTextField], a background stop releases the
 * recorder in that call, his edit stops it, and no file appears in the app's data or cache dirs.
 */
class DictationInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext

    @Test
    fun theAppRequestsTheMicrophone() {
        val info = target.packageManager.getPackageInfo(target.packageName, PackageManager.GET_PERMISSIONS)
        assertTrue(Manifest.permission.RECORD_AUDIO in info.requestedPermissions.orEmpty())
    }

    @Test
    fun liveWordsGoIntoTheFieldAndABackgroundStopReleasesTheRecorderInTheCall() {
        val files = listing()
        val released = mutableListOf<Long>()
        val words = Channel<SttEvent>(Channel.UNLIMITED)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lateinit var input: EditText
        lateinit var dictation: PhoneDictation
        instrumentation.runOnMainSync {
            input = EditText(target).apply { setText("Hello") }
            dictation = dictationOn(input, scope, words, released)
            dictation.tap()
        }
        words.trySend(SttEvent.Words("from the phone"))
        Thread.sleep(WAIT_MS)
        instrumentation.runOnMainSync {
            assertEquals("Hello from the phone", input.text.toString())
            assertTrue(dictation.listening)
            dictation.background()
            assertEquals("released in the stop call itself", 1, released.size)
            assertFalse(dictation.listening)
        }
        words.trySend(SttEvent.Words("from the phone later"))
        Thread.sleep(WAIT_MS)
        instrumentation.runOnMainSync { assertEquals("Hello from the phone", input.text.toString()) }
        scope.cancel()
        assertEquals("no file appeared", files, listing())
    }

    @Test
    fun hisOwnEditInTheRealFieldStopsTheDictationAndIsKept() {
        val released = mutableListOf<Long>()
        val words = Channel<SttEvent>(Channel.UNLIMITED)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lateinit var input: EditText
        lateinit var dictation: PhoneDictation
        instrumentation.runOnMainSync {
            input = EditText(target)
            dictation = dictationOn(input, scope, words, released)
            input.addTextChangedListener(
                object : android.text.TextWatcher {
                    override fun beforeTextChanged(
                        s: CharSequence?,
                        start: Int,
                        count: Int,
                        after: Int,
                    ) = Unit

                    override fun onTextChanged(
                        s: CharSequence?,
                        start: Int,
                        before: Int,
                        count: Int,
                    ) = Unit

                    override fun afterTextChanged(s: android.text.Editable?) = dictation.edited()
                },
            )
            dictation.tap()
        }
        words.trySend(SttEvent.Words("hello"))
        Thread.sleep(WAIT_MS)
        instrumentation.runOnMainSync {
            assertTrue("our own write is not his edit", dictation.listening)
            input.text.append("!")
            assertFalse(dictation.listening)
            assertEquals("hello!", input.text.toString())
        }
        scope.cancel()
    }

    private fun listing(): Set<String> {
        val dirs =
            listOfNotNull(
                target.filesDir,
                target.cacheDir,
                target.codeCacheDir,
                target.getExternalFilesDir(null),
            )
        return dirs.flatMap(::filesIn).toSet()
    }

    private fun filesIn(dir: File): List<String> {
        val files = dir.walkTopDown().filter(File::isFile)
        return files.map { it.path }.toList()
    }

    private fun dictationOn(
        input: EditText,
        scope: CoroutineScope,
        words: Channel<SttEvent>,
        released: MutableList<Long>,
    ): PhoneDictation {
        val recorder =
            object : DictationRecorder {
                override fun packets(): Flow<ByteArray> =
                    flow {
                        while (true) {
                            delay(10)
                            emit(ByteArray(FRAME_BYTES))
                        }
                    }

                override fun release() {
                    released += System.nanoTime()
                }
            }
        val speech =
            NativeAiSpeech { audio ->
                channelFlow {
                    launch { audio.collect { } }
                    for (event in words) send(event)
                }
            }
        val ports = DictationPorts(recorder, speech, granted, EditTextField(input))
        return PhoneDictation(ports, NativeAiEnv({ System.currentTimeMillis() }), scope)
    }

    private val granted =
        object : AskPort {
            override val packageName: String = "app.example"
            override var asked: Boolean = false

            override fun granted() = true

            override fun rationale() = false

            override fun request(code: Int) = Unit

            override fun start(
                action: String,
                data: String,
            ) = Unit
        }
}
