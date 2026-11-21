// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.glasses.port.FakeGlasses
import app.hudcompanion.glasses.port.GlassesSettings
import app.hudcompanion.sat.androidRoot
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesControls
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.state.QuickRowInputs
import app.hudcompanion.ui.home.MirrorCardModel
import app.hudcompanion.ui.home.MirrorPanel
import app.hudcompanion.ui.home.mirrorCard
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

private class MemoryStorage : SettingsStorage {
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
 * T1.412j fix round, BLOCKER 1 of the join review: a Silent tap on Home must repaint the mirror card. Behavioural: a
 * real [QuickRowInputs] over a real [SettingsStore], and a stand-in `render` that does exactly what `HomePage.render`
 * does for the card (it reads `quick.state.value` and builds `mirrorCard(facts, inputs.paused, screen.green)`; GS-4:
 * the colour and its TalkBack words follow the glasses display state, here reported active); the tap goes through
 * the handler `HomePage` installs on the Silent tile ([silentTap]). Without the repaint the card stays the one drawn
 * before the tap. T1.462: the tap sends the firmware's silent frame through the port ([FakeGlasses], linked) and the
 * flag follows only a write that passed; a refused one repaints the state before it.
 */
class HomeSilentTapTest {
    private val glasses = FakeGlasses().also { it.linkUp() }

    init {
        GlassesControls.publish(GlassesSettings.UNKNOWN) // a value another test followed must not leak in
        GlassesControls.port = glasses
    }

    @AfterEach
    fun unwire() {
        GlassesControls.port = null
        GlassesControls.publish(GlassesSettings.UNKNOWN)
    }

    private val quick = QuickRowInputs(SettingsStore(MemoryStorage(), SettingsLog {}))
    private val g87 = BatteryPill.Level(87, low = false, charging = false)
    private val connected = HomeFacts(LinkRowState.UP, null, GlassesState.G5_CONNECTED, g87)
    private val drawn = mutableListOf<MirrorCardModel>()

    /** `HomePage.render` for the card: the facts shown last, the inputs read at the moment of drawing. */
    private var shown: HomeFacts? = null

    private fun render(facts: HomeFacts) {
        shown = facts
        drawn += mirrorCard(facts, quick.state.value.paused, green = true)
    }

    private val tap = silentTap(quick) { shown?.let(::render) }

    @Test
    fun `the Silent tap in a connected state draws the card again, paused, its words still those of the display`() {
        render(connected)
        assertEquals(MirrorPanel.LIVE, drawn.last().panel)
        assertEquals(R.string.app_home_preview_on, drawn.last().description)

        tap(true)

        assertEquals(2, drawn.size, "one more draw after the tap")
        assertEquals(MirrorPanel.PAUSED, drawn.last().panel, "Silent mode dims the display")
        assertEquals(R.string.app_home_preview_on, drawn.last().description, "GS-4: the words follow the display")
    }

    @Test
    fun `turning Silent off again draws the card on again`() {
        render(connected)
        tap(true)
        tap(false)

        assertEquals(3, drawn.size)
        assertEquals(MirrorPanel.LIVE, drawn.last().panel)
        assertEquals(R.string.app_home_preview_on, drawn.last().description)
        assertFalse(quick.state.value.paused)
    }

    @Test
    fun `the tap writes the flag to the store and, before Home showed anything, draws nothing`() {
        tap(true)

        assertTrue(quick.state.value.paused, "the store holds the flag")
        assertEquals(0, drawn.size, "nothing shown yet, nothing to repaint")
        render(connected)
        assertEquals(MirrorPanel.PAUSED, drawn.last().panel, "the first draw reads the flag")
    }

    @Test
    fun `a refused silent write repaints the card as it was`() {
        render(connected)
        glasses.linkDown()
        tap(true)
        assertEquals(2, drawn.size, "the tap still repaints")
        assertEquals(MirrorPanel.LIVE, drawn.last().panel, "the write did not pass: not paused")
        assertFalse(quick.state.value.paused)
        assertEquals(listOf("setSilent"), glasses.settingsWrites.map { it.kind })
    }

    @Test
    fun `HomePage installs the handler on the Silent tile`() {
        val page = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages/HomePage.kt").readText()
        assertTrue("onSilent = silentTap(quick)" in page, "the Silent tile goes through silentTap")
        assertTrue("shown?.let(::render)" in page, "and repaints the facts shown last")
    }
}
