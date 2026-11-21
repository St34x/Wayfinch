// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.page.GlassesPicture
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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.263, the controller's pages for the Home mirror: [GlassesController.picture] is the page the current adapter's
 * lens shows (the HUD's `show` / `clear`), [GlassesController.lastPage] the last one any adapter showed; a drop, a
 * release and a new adapter keep the last page, a forget drops both, and nothing is logged.
 */
class GlassesControllerPictureTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val adapters = mutableListOf<FakeGlassesText>()
    private val glasses = GlassesController({ FakeGlassesText().also { adapters += it } }, scope)

    @AfterEach
    fun close() = scope.cancel()

    private fun connected(): FakeGlassesText {
        glasses.connect()
        return adapters.last().also { it.setState(GlassesTextState.CONNECTED) }
    }

    @Test
    fun `the page the HUD sends is the picture now and the last page`() {
        connected()
        assertNull(glasses.picture.value, "nothing sent yet")
        glasses.show("Turn left in 200 m")
        assertEquals(GlassesPicture.textWall("Turn left in 200 m"), glasses.picture.value)
        assertEquals(glasses.picture.value, glasses.lastPage)
        glasses.show("Arrived")
        assertEquals(GlassesPicture.textWall("Arrived"), glasses.lastPage, "each sent page replaces the last")
        glasses.clear()
        assertEquals(GlassesPicture.empty(), glasses.picture.value, "a clear is an empty lens")
        assertEquals(GlassesPicture.empty(), glasses.lastPage)
    }

    @Test
    fun `nothing sent while not connected reaches the picture`() {
        glasses.connect()
        glasses.show("not on the lens")
        assertNull(glasses.picture.value)
        assertNull(glasses.lastPage)
    }

    @Test
    fun `a drop and a reconnect keep the last page but show no old page now`() {
        val adapter = connected()
        glasses.show("before the drop")
        adapter.setState(GlassesTextState.DISCONNECTED)
        assertNull(glasses.picture.value, "dropped: no page now")
        assertEquals(GlassesPicture.textWall("before the drop"), glasses.lastPage, "the last page stays")
        adapter.setState(GlassesTextState.CONNECTED)
        assertNull(glasses.picture.value, "reconnected: no page until the first new write")
        glasses.show("after")
        assertEquals(GlassesPicture.textWall("after"), glasses.picture.value)
    }

    @Test
    fun `release and a new adapter keep the last page, the new adapter starts with none`() {
        connected()
        glasses.show("last words")
        glasses.release()
        assertNull(glasses.picture.value)
        assertEquals(GlassesPicture.textWall("last words"), glasses.lastPage)
        connected()
        assertEquals(2, adapters.size, "a new adapter")
        assertNull(glasses.picture.value, "the new adapter shows nothing yet")
        assertEquals(GlassesPicture.textWall("last words"), glasses.lastPage)
        glasses.cancel()
        assertNull(glasses.picture.value)
        assertEquals(GlassesPicture.textWall("last words"), glasses.lastPage, "Disconnect keeps it too")
    }

    @Test
    fun `forget keeps no page, connected or not`() {
        connected()
        glasses.show("private page")
        glasses.forget()
        assertNull(glasses.picture.value)
        assertNull(glasses.lastPage, "forget: nothing of the glasses is kept")
        connected()
        glasses.show("again")
        glasses.release()
        glasses.forget()
        assertNull(glasses.lastPage, "forget with no adapter drops the last page as well")
    }

    @Test
    fun `an old adapter's late page never reaches the controller`() {
        val old = connected()
        glasses.cancel()
        old.setState(GlassesTextState.CONNECTED)
        old.showText("late page of a released adapter")
        assertNull(glasses.picture.value)
        assertNull(glasses.lastPage)
    }

    @Test
    fun `the controller never logs or stores a page`() {
        val source = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/service/GlassesController.kt").readText()
        val code = source.lines().filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("/**") }
        val logging = code.filter { "line(" in it || "Log." in it || "println" in it }
        assertFalse(logging.any { "picture" in it || "page" in it || "Page" in it }, "a page in a log line: $logging")
        assertFalse(code.any { "SharedPreferences" in it || "File(" in it || "putString" in it }, "a page stored")
    }
}
