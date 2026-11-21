// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.glasses.port.FakeGlasses
import app.hudcompanion.glasses.port.GlassesSettings
import app.hudcompanion.sat.androidRoot
import app.hudcompanion.ui.PageId
import app.hudcompanion.ui.PageStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The HeadUp display page's state over the real [GlassesControls] and a [FakeGlasses] port that records each
 * settings call: the switch and the angle show what the glasses reported, nothing is usable or sent before they did,
 * the angle only while the switch is reported ON, OFF is the switch frame alone, Reset is 30 degrees, and a refused
 * write (no link: the same path as a gate refusal) leaves the reported values.
 */
class HeadUpModelTest {
    private val glasses = FakeGlasses()
    private val lines = mutableListOf<String>()
    private val model = HeadUpModel()

    init {
        GlassesControls.publish(GlassesSettings.UNKNOWN) // a value another test followed must not leak in
        GlassesControls.port = glasses
        GlassesControls.log = { lines += it }
        glasses.linkUp()
    }

    @AfterEach
    fun release() {
        GlassesControls.port = null
        GlassesControls.log = {}
        GlassesControls.publish(GlassesSettings.UNKNOWN)
    }

    private fun writes() = glasses.settingsWrites.map { it.kind to it.value }

    private fun reported(
        on: Boolean?,
        angle: Int?,
    ) = GlassesControls.publish(GlassesSettings(headUp = on, headUpAngle = angle))

    @Test
    fun `the switch is unknown and writes nothing until the glasses reported it`() {
        assertNull(model.switchState())
        assertFalse(model.setSwitch(true))
        assertFalse(model.setSwitch(false))
        assertEquals(emptyList<Pair<String, List<Int>>>(), writes())
        reported(on = false, angle = null)
        assertEquals(false, model.switchState())
    }

    @Test
    fun `switching off sends the switch frame alone and the angle stays as reported`() {
        reported(on = true, angle = 40)
        assertTrue(model.setSwitch(false))
        assertEquals(listOf("setHeadUp" to listOf(0)), writes())
        assertEquals(false, model.switchState())
        assertEquals(40, model.angle(), "no angle frame: the angle the glasses hold is still shown")
        assertEquals(listOf("settings: set headup=false sent"), lines)
    }

    @Test
    fun `switching on sends the switch frame alone`() {
        reported(on = false, angle = 40)
        assertTrue(model.setSwitch(true))
        assertEquals(listOf("setHeadUp" to listOf(1)), writes())
        assertEquals(true, model.switchState())
        assertEquals("settings: set headup=true sent", lines.single())
    }

    @Test
    fun `a refused switch write leaves the switch on the reported state`() {
        reported(on = true, angle = 40)
        glasses.linkDown()
        assertFalse(model.setSwitch(false))
        assertEquals(true, model.switchState())
        assertEquals("settings: set headup=false refused", lines.single())
        GlassesControls.port = null
        assertFalse(model.setSwitch(false), "no port (a release build): refused too")
        assertEquals(true, model.switchState())
    }

    @Test
    fun `the fan shows the reported angle and is usable only with the switch reported on and an angle`() {
        assertFalse(model.fanEnabled(), "nothing read yet")
        assertNull(model.angle())
        reported(on = true, angle = null)
        assertFalse(model.fanEnabled(), "the switch without an angle")
        GlassesControls.publish(GlassesSettings.UNKNOWN)
        reported(on = null, angle = 40)
        assertFalse(model.fanEnabled(), "an angle without the switch")
        reported(on = false, angle = 40)
        assertFalse(model.fanEnabled(), "the switch reported off")
        assertEquals(40, model.angle(), "the angle still shows while the fan is disabled")
        reported(on = true, angle = 40)
        assertTrue(model.fanEnabled())
        assertEquals(40, model.angle())
    }

    @Test
    fun `no angle and no Reset goes out while the switch is off or not read`() {
        assertFalse(model.send(20))
        assertFalse(model.reset())
        reported(on = false, angle = 40)
        assertFalse(model.send(20))
        assertFalse(model.reset())
        assertEquals(emptyList<Pair<String, List<Int>>>(), writes(), "an angle write would send the switch-on frame")
        assertEquals(40, model.angle())
    }

    @Test
    fun `an angle goes out through the driver's head-up angle write and the fan follows it`() {
        reported(on = true, angle = 40)
        assertTrue(model.send(20))
        assertTrue(model.send(0))
        assertEquals(listOf("setHeadUpAngle" to listOf(20), "setHeadUpAngle" to listOf(0)), writes())
        assertEquals(0, model.angle())
        assertEquals(listOf("settings: set headup=true angle=20 sent", "settings: set headup=true angle=0 sent"), lines)
    }

    @Test
    fun `a refused angle write puts the fan back on the reported angle`() {
        reported(on = true, angle = 40)
        glasses.linkDown()
        assertFalse(model.send(20))
        assertEquals(40, model.angle())
        assertEquals("settings: set headup=true angle=20 refused", lines.single())
    }

    @Test
    fun `a later report of the glasses moves the switch and the angle and tells the listeners`() {
        var told = 0
        val watch = GlassesControls.listen { told++ }
        reported(on = true, angle = 40)
        assertTrue(model.send(20))
        reported(on = true, angle = 25) // the read reply after the write says what the glasses hold
        assertEquals(25, model.angle())
        reported(on = false, angle = 25)
        assertEquals(false, model.switchState())
        assertFalse(model.fanEnabled())
        watch.close()
        assertEquals(4, told, "three reports and one followed write")
    }

    @Test
    fun `Reset to default sends 30 degrees through the angle write`() {
        reported(on = true, angle = 15)
        assertTrue(model.reset())
        assertEquals(listOf("setHeadUpAngle" to listOf(30)), writes())
        assertEquals(30, model.angle())
    }

    @Test
    fun `a refused Reset leaves the reported angle`() {
        reported(on = true, angle = 15)
        glasses.linkDown()
        assertFalse(model.reset())
        assertEquals(15, model.angle())
        assertEquals("settings: set headup=true angle=30 refused", lines.single())
    }

    @Test
    fun `the Display row reads the head-up switch the glasses reported, nothing before, and writes nothing`() {
        assertNull(model.switchState(), "not reported yet: the row's value is unknown, so the row is disabled")
        reported(on = true, angle = 40)
        assertEquals(true, model.switchState())
        reported(on = false, angle = 40)
        assertEquals(false, model.switchState())
        val display = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages/DisplayPage.kt").readText()
        val parts = listOf("read = model::switchState", "write = { false }", "listen = GlassesControls::listen")
        assertTrue(parts.all { it in display }, "the row reads the switch, listens, writes nothing")
        assertTrue("SettingRowForm.Value(word, onOpen)" in display, "a value row whose tap opens the page")
        assertEquals(emptyList<Pair<String, List<Int>>>(), writes())
    }

    @Test
    fun `the HeadUp page is a sub-page of Display and Back returns to Display`() {
        val nav = PageStack()
        nav.select(PageId.SETTINGS)
        nav.push(PageId.DISPLAY)
        nav.push(PageId.HEADUP)
        assertEquals(PageId.HEADUP, nav.top)
        assertFalse(nav.barShown, "no bottom bar on a sub-page")
        assertTrue(nav.back())
        assertEquals(PageId.DISPLAY, nav.top)
    }

    @Test
    fun `the Display row sits between Screen position and Brightness scale and the shell routes it to the page`() {
        val ui = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui")
        val display = File(ui, "pages/DisplayPage.kt").readText()
        assertTrue("open(PageId.HEADUP)" in display, "the row opens the HeadUp page")
        val order = listOf("autoBrightnessRow(context, style, store)", "position,", "headUp,", "numberRow(")
        val at = order.map { display.indexOf(it) }
        assertTrue(at.all { it >= 0 } && at == at.sorted(), "rows in the design's order: $order at $at")
        val shell = File(ui, "ShellActivity.kt").readText()
        assertTrue("PageId.HEADUP to { HeadUpPage.build(this, style, ::back) }" in shell, "the shell builds the page")
    }
}
