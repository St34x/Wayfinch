// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.page.GlassesPicture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** T1.417 on the text path: `GlassesText.picture` of the real adapter (fake driver) and of `FakeGlassesText`. */
class GlassesTextPictureTest {
    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun adapter() = G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) { FakeTextDriver() }

    private fun hooks() = checkNotNull(DriverHooks.listener)

    private fun connected(): G2GlassesText =
        adapter().also {
            it.connect()
            hooks().authDone()
        }

    @Test
    fun `T1_417-AC-1 showText publishes the text wall, clear the empty picture, only while connected`() {
        val glasses = adapter()
        assertNull(glasses.picture.value)
        glasses.showText("before connect")
        glasses.connect()
        glasses.showText("while connecting")
        assertNull(glasses.picture.value)
        hooks().authDone()
        assertNull(glasses.picture.value, "a new connection starts null until its first write")
        glasses.showText("shown")
        assertEquals(GlassesPicture.textWall("shown"), glasses.picture.value)
        glasses.clear()
        assertEquals(GlassesPicture.empty(), glasses.picture.value)
    }

    @Test
    fun `T1_417-AC-3 a lost link sets the picture to null`() {
        val lost = connected()
        lost.showText("a")
        hooks().log("${G2GlassesText.DISCONNECTED}LEFT")
        assertEquals(GlassesTextState.DISCONNECTED, lost.state.value)
        assertNull(lost.picture.value)
    }

    @Test
    fun `T1_417-AC-3 an ERROR state sets the picture to null`() {
        val failed = connected()
        failed.showText("b")
        hooks().permissionMissing()
        assertEquals(GlassesTextState.ERROR, failed.state.value)
        assertNull(failed.picture.value)
    }

    @Test
    fun `T1_417-AC-3 release sets the picture to null`() {
        val released = connected()
        released.showText("c")
        released.release()
        assertNull(released.picture.value)
    }

    @Test
    fun `T1_417-AC-3 forget sets the picture to null`() {
        val forgotten = connected()
        forgotten.showText("d")
        forgotten.forget()
        assertNull(forgotten.picture.value)
    }

    @Test
    fun `T1_417-AC-3 a second auth without a state change starts a new connection with no picture`() {
        val glasses = connected()
        glasses.showText("old")
        hooks().authDone()
        assertNull(glasses.picture.value)
    }

    @Test
    fun `T1_417-AC-3 a text written after the link was lost does not come back`() {
        val glasses = connected()
        hooks().log("${G2GlassesText.DISCONNECTED}LEFT")
        glasses.showText("late")
        glasses.clear()
        assertNull(glasses.picture.value)
    }

    @Test
    fun `the fake takes the same rules, the state is the test's to set`() {
        val fake = FakeGlassesText()
        fake.showText("ignored while disconnected")
        assertNull(fake.picture.value)
        fake.setState(GlassesTextState.CONNECTED)
        assertNull(fake.picture.value)
        fake.showText("hi")
        assertEquals(GlassesPicture.textWall("hi"), fake.picture.value)
        fake.clear()
        assertEquals(GlassesPicture.empty(), fake.picture.value)
        for (state in listOf(GlassesTextState.DISCONNECTED, GlassesTextState.ERROR, GlassesTextState.CONNECTING)) {
            fake.setState(GlassesTextState.CONNECTED)
            fake.showText("x")
            fake.setState(state)
            assertNull(fake.picture.value, "$state")
        }
        fake.setState(GlassesTextState.CONNECTED)
        fake.showText("y")
        fake.release()
        assertNull(fake.picture.value)
        fake.setState(GlassesTextState.CONNECTED)
        fake.showText("z")
        fake.forget()
        assertNull(fake.picture.value)
    }
}
