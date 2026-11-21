// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.sat.androidRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.450: the turn's partial wake lock is held from WAKE_UP to EXIT only and goes on EXIT, link loss, error and
 * Disconnect; it has no time ceiling (a turn has no length limit).
 */
class TurnWakeLockTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val adapters = mutableListOf<FakeGlassesText>()
    private val wakes = mutableListOf<Boolean>()
    private val glasses =
        GlassesController({ FakeGlassesText().also { adapters += it } }, scope, wake = { wakes += it })

    @AfterEach
    fun close() = scope.cancel()

    private fun connected(): FakeGlassesText {
        glasses.connect()
        return adapters.last().also { it.setState(GlassesTextState.CONNECTED) }
    }

    @Test
    fun `held from WAKE_UP to EXIT, nothing while idle`() {
        connected()
        assertEquals(emptyList<Boolean>(), wakes, "no wake lock while idle")
        glasses.linkBusy(true) // WAKE_UP
        glasses.linkBusy(false) // EXIT
        assertEquals(listOf(true, false), wakes)
        glasses.linkBusy(false)
        assertEquals(listOf(true, false), wakes, "a second EXIT releases nothing more")
    }

    @Test
    fun `released on link loss and on error`() {
        val adapter = connected()
        glasses.linkBusy(true)
        adapter.setState(GlassesTextState.DISCONNECTED)
        assertEquals(listOf(true, false), wakes, "link loss releases")
        adapter.setState(GlassesTextState.CONNECTED)
        glasses.linkBusy(true)
        adapter.setState(GlassesTextState.ERROR)
        assertEquals(listOf(true, false, true, false), wakes, "an error releases")
    }

    @Test
    fun `released on Disconnect, and a WAKE_UP without the link holds nothing`() {
        connected()
        glasses.linkBusy(true)
        glasses.cancel()
        assertEquals(listOf(true, false), wakes)
        glasses.linkBusy(true) // the new adapter is not connected
        assertEquals(listOf(true, false), wakes)
    }

    @Test
    fun `the wake lock has no time ceiling`() {
        val owner = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/service/GlassesOwner.kt").readText()
        val hold = owner.substringAfter("object TurnWakeLock")
        assertFalse(Regex("""acquire\(\s*\w""").containsMatchIn(hold), "an acquire with a timeout is back")
    }
}
