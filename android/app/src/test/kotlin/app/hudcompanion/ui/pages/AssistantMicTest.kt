// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.Manifest
import android.content.pm.PackageManager
import app.hudcompanion.conversation.DictationRig
import app.hudcompanion.weather.MicAsk
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The Assistant tab's routing of the shell's callbacks into the bound dictation (the dictation fakes all round). */
class AssistantMicTest {
    @Test
    fun `Android's Allow for the mic starts the dictation of that tap with no second tap`() =
        runTest {
            val rig = DictationRig(backgroundScope) { currentTime }
            val mic = AssistantMic().apply { phone = rig.dictation }
            rig.ask.grant = false
            rig.dictation.tap()
            runCurrent()
            assertEquals(1, rig.ask.requests.size, "Android's dialog was asked for once")
            rig.ask.grant = true
            mic.permission(arrayOf(MicAsk.PERMISSION), intArrayOf(PackageManager.PERMISSION_GRANTED))
            runCurrent()
            assertTrue(rig.dictation.listening)
            assertEquals(1, rig.recorder.started)
            assertEquals(1, rig.ask.requests.size, "no second dialog")
        }

    @Test
    fun `Deny an empty answer or another permission's answer start nothing and leave the mic idle`() =
        runTest {
            val rig = DictationRig(backgroundScope) { currentTime }
            val mic = AssistantMic().apply { phone = rig.dictation }
            rig.ask.grant = false
            rig.dictation.tap()
            runCurrent()
            rig.ask.grant = true
            val granted = intArrayOf(PackageManager.PERMISSION_GRANTED)
            mic.permission(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), granted)
            mic.permission(emptyArray(), IntArray(0))
            mic.permission(arrayOf(MicAsk.PERMISSION), IntArray(0))
            runCurrent()
            assertFalse(rig.dictation.listening, "only the mic's own answer reaches the dictation")
            mic.permission(arrayOf(MicAsk.PERMISSION), intArrayOf(PackageManager.PERMISSION_DENIED))
            runCurrent()
            assertFalse(rig.dictation.listening)
            assertEquals(0, rig.recorder.started)
            assertNull(rig.mic.holder)
        }

    @Test
    fun `leaving the chat releases the recorder in that call keeps the text and coming back starts nothing`() =
        runTest {
            val rig = DictationRig(backgroundScope) { currentTime }
            val mic = AssistantMic().apply { phone = rig.dictation }
            rig.field.value = "typed before"
            rig.dictation.tap()
            runCurrent()
            advanceTimeBy(50)
            assertTrue(rig.dictation.listening)
            val clock = currentTime
            mic.away()
            assertEquals(1, rig.recorder.released, "released in the callback itself")
            assertEquals(clock, currentTime, "clock unchanged")
            assertFalse(rig.dictation.listening)
            assertNull(rig.mic.holder)
            assertEquals("typed before", rig.field.value)
            advanceTimeBy(1_000)
            mic.away()
            assertEquals(1, rig.recorder.started, "no capture after it, coming back does not restart it")
            assertEquals(1, rig.lines.count { it.startsWith("dictation: stop reason=background") })
        }

    @Test
    fun `with no dictation bound or an idle one the callbacks do nothing`() =
        runTest {
            val unbound = AssistantMic()
            unbound.away()
            unbound.permission(arrayOf(MicAsk.PERMISSION), intArrayOf(PackageManager.PERMISSION_GRANTED))
            val rig = DictationRig(backgroundScope) { currentTime }
            AssistantMic().apply { phone = rig.dictation }.away()
            assertEquals(0, rig.recorder.released)
            assertTrue(rig.lines.none { it.startsWith("dictation:") })
        }
}
