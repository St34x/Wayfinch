// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.glasses.port.FakeGlasses
import app.hudcompanion.glasses.port.GlassesSettings
import app.hudcompanion.sat.androidRoot
import app.hudcompanion.state.GlassesControls
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

private class AutoMemoryStorage : SettingsStorage {
    private val values = mutableMapOf<String, String>()

    override fun read(name: String): String? = values[name]

    override fun write(
        name: String,
        text: String,
    ) {
        values[name] = text
    }
}

/**
 * The Auto brightness switch row of the Display page (operator 2026-11-15: Auto lives only in Settings; SET-1: on the
 * Display page): the binding the row is built on sends the auto frame through `QuickRowInputs.setAuto` on a real
 * store and a linked [FakeGlasses]; a refused write leaves the state, and so the switch, as it was; what the glasses
 * reported wins over the stored value. The row's wiring in `DisplayPage` is checked on the source, as
 * `HomeSilentTapTest` does for Home.
 */
class DisplayAutoBrightnessTest {
    private val glasses = FakeGlasses().also { it.linkUp() }

    init {
        GlassesControls.publish(GlassesSettings.UNKNOWN) // a value another test followed must not leak in
        GlassesControls.port = glasses
    }

    @AfterEach
    fun release() {
        GlassesControls.port = null
        GlassesControls.publish(GlassesSettings.UNKNOWN)
    }

    private val binding = DisplayPage.autoBrightness(SettingsStore(AutoMemoryStorage(), SettingsLog {}))

    @Test
    fun `the Auto binding sends the auto frame on and off through setAuto`() {
        assertTrue(binding.write(false))
        assertTrue(binding.write(true))

        assertEquals(
            listOf("setAutoBrightness" to listOf(0), "setAutoBrightness" to listOf(1)),
            glasses.settingsWrites.map { it.kind to it.value },
            "the auto frame alone, off then on",
        )
        assertEquals(true, binding.read())
    }

    @Test
    fun `a refused Auto write is false and the binding reads the state before it again`() {
        binding.write(false)
        glasses.linkDown()

        assertFalse(binding.write(true))

        assertEquals(false, binding.read())
        assertEquals(listOf("setAutoBrightness", "setAutoBrightness"), glasses.settingsWrites.map { it.kind })
    }

    @Test
    fun `what the glasses reported wins over the stored auto value`() {
        binding.write(true)
        GlassesControls.publish(GlassesSettings(auto = false))

        assertEquals(false, binding.read())
    }

    @Test
    fun `the Display page has the Auto row, the Settings page has none and Home has no sheet`() {
        val pages = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages")
        val display = File(pages, "DisplayPage.kt").readText()
        assertTrue("autoBrightnessRow(context, style, store)" in display, "the row is on the Display page")
        assertTrue("autoBrightness(store)" in display, "the row is bound to the glasses value")
        val settings = File(pages, "SettingsPage.kt").readText()
        assertFalse("autoBrightness" in settings || "QuickRowInputs" in settings, "no Auto row on the Settings root")
        val home = File(pages, "HomePage.kt").readText()
        assertFalse("BrightnessSheet" in home || "openSheet" in home || "onBrightnessTap" in home, "no sheet on Home")
        assertFalse(File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/home/BrightnessSheet.kt").exists())
    }
}
