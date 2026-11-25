// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.sat.ManifestRules
import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Source and manifest rules of the phone-mic dictation: one recorder, one ask helper, no audio to the server. */
class DictationRulesTest {
    private val main = File(androidRoot, "app/src/main/kotlin/app/hudcompanion")
    private val dictation = listOf("conversation/PhoneDictation.kt", "conversation/DictationMic.kt")

    private fun mainSources(): List<File> =
        File(androidRoot, ".")
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" && "/src/main/" in it.invariantSeparatorsPath }
            .toList()

    private fun dictationText(): String = dictation.joinToString("\n") { File(main, it).readText() }

    @Test
    fun `the platform recorder is built in exactly one file`() {
        val builders = mainSources().filter { "AudioRecord(" in it.readText() }.map { it.name }
        assertEquals(listOf("DictationMic.kt"), builders)
    }

    @Test
    fun `the microphone permission is named only by the one ask helper`() {
        val namers = mainSources().filter { "RECORD_AUDIO" in it.readText() }.map { it.name }
        assertEquals(listOf("WeatherAsk.kt"), namers)
    }

    @Test
    fun `the dictation is built only by its wiring and started only from the tap or the grant of that tap`() {
        val builders = mainSources().filter { "PhoneDictation(" in it.readText() }.map { it.name }.sorted()
        assertEquals(listOf("DictationMic.kt", "PhoneDictation.kt"), builders)
        val source = File(main, "conversation/PhoneDictation.kt").readText()
        assertEquals(3, Regex("\\bbegin\\(\\)").findAll(source).count(), "declared once, two calls")
        assertTrue("private fun begin()" in source)
    }

    @Test
    fun `the dictation sends no audio frame and opens no socket of its own`() {
        val text = dictationText()
        listOf("AudioStart", "AudioChunk", "AudioEnd", "audio.start", "sendAudio", "sendClip", "OkHttp", "WebSocket")
            .forEach { assertTrue(it !in text, "dictation source names $it") }
        assertTrue("SocketSpeechStreams(SpeechSockets(" in text, "the one host-checked opener")
    }

    @Test
    fun `the dictation writes no audio to a file or a cache`() {
        val text = dictationText()
        listOf("FileOutputStream", "openFileOutput", "cacheDir", "filesDir", "File(", "writeBytes")
            .forEach { assertTrue(it !in text, "dictation source names $it") }
    }

    @Test
    fun `the dictation uses no library beyond the platform and our own modules`() {
        val imports =
            dictationText().lines().filter { it.startsWith("import ") }.map { it.removePrefix("import ") }
        val own = listOf("android.", "app.hudcompanion.", "kotlinx.", "java.")
        val foreign = imports.filterNot { i -> own.any(i::startsWith) }
        assertEquals(emptyList<String>(), foreign)
    }

    @Test
    fun `the manifest asks for the microphone with a dictation row and no microphone service`() {
        val manifest = File(androidRoot, "app/src/main/AndroidManifest.xml").readText()
        assertTrue("android.permission.RECORD_AUDIO" in manifest)
        assertTrue("android:foregroundServiceType=\"microphone\"" !in manifest)
        val allowlist = File(androidRoot, "app/src/test/resources/sat/permission-allowlist.txt").readLines()
        val row = allowlist.indexOf("android.permission.RECORD_AUDIO")
        assertTrue(row > 1 && allowlist.subList(row - 2, row).any { it.startsWith("#") && "dictation" in it })
        assertTrue("android.permission.FOREGROUND_SERVICE_MICROPHONE" in ManifestRules.DENIED_PERMISSIONS)
    }
}
