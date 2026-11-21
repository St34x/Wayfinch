// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FakeGlassesTextTest {
    @Test
    fun `every call is recorded in order with its timestamp and text`() {
        var now = 100L
        val fake = FakeGlassesText { now++ }
        fake.connect()
        fake.showText("one")
        fake.clear()
        fake.showText("two")
        fake.release()
        val expected =
            listOf(
                FakeGlassesText.Call(100, FakeGlassesText.Kind.CONNECT),
                FakeGlassesText.Call(101, FakeGlassesText.Kind.SHOW_TEXT, "one"),
                FakeGlassesText.Call(102, FakeGlassesText.Kind.CLEAR),
                FakeGlassesText.Call(103, FakeGlassesText.Kind.SHOW_TEXT, "two"),
                FakeGlassesText.Call(104, FakeGlassesText.Kind.RELEASE),
            )
        assertEquals(expected, fake.calls)
    }

    @Test
    fun `the state is the test's to set and release ends in RELEASED`() {
        val fake = FakeGlassesText()
        assertEquals(GlassesTextState.DISCONNECTED, fake.state.value)
        fake.setState(GlassesTextState.CONNECTED)
        assertEquals(GlassesTextState.CONNECTED, fake.state.value)
        fake.release()
        assertEquals(GlassesTextState.RELEASED, fake.state.value)
    }
}
