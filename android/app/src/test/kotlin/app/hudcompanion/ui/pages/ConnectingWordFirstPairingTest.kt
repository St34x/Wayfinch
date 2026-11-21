// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.state.PairFailure
import app.hudcompanion.state.deriveGlassesState
import app.hudcompanion.ui.home.MirrorPanel
import app.hudcompanion.ui.home.mirrorCard
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * QA T1.386d, written from the spec text only (`21-flows-device.md` 3.1 words ruling 2026-11-09, G0 row;
 * `10-phone-screens.md` PS-42 rows 1-3 and the Home glasses tile): with no pin and the driver CONNECTING the PS-42
 * state line and the Home glasses tile both read "Connecting…" while the derived state stays G0; G0 idle reads
 * "Not paired"; the bar shows no battery and no mirror; no caption under the bar; and the words come back to
 * "Not paired" after a failure.
 */
class ConnectingWordFirstPairingTest {
    /** The facts the reader builds with no pin: a first connect that ended in ERROR is the held CONNECT_FAILED. */
    private fun facts(driver: GlassesTextState) =
        pageFacts(
            pin = false,
            driver = driver,
            pairFailure = PairFailure.CONNECT_FAILED.takeIf { driver == GlassesTextState.ERROR },
        )

    private fun page(driver: GlassesTextState) = glassesPageModel(facts(driver), forgetFailed = false)

    /** What Home feeds for the same facts: the derived state and the pairing flag, as the debug feed derives them. */
    private fun homeFacts(driver: GlassesTextState): HomeFacts {
        val facts = facts(driver)
        val state = deriveGlassesState(facts)
        return HomeFacts(LinkRowState.UP, null, state, BatteryPill.None, pairing = isConnecting(state, facts))
    }

    private fun english(key: String): String {
        val paths = listOf("src/main/res/values/strings_home.xml", "app/src/main/res/values/strings_home.xml")
        val file = paths.map(::File).first { it.isFile }
        val found = Regex("<string name=\"$key\">([^<]*)</string>").find(file.readText())
        return checkNotNull(found) { "no string $key" }.groupValues[1]
    }

    @Test
    fun `the two words are the specified English texts`() {
        assertEquals("Not paired", english("app_home_glasses_none"))
        assertEquals("Connecting…", english("app_home_glasses_connecting"))
    }

    @Test
    fun `idle with no pin reads Not paired on PS-42 and on the Home tile`() {
        val idle = page(GlassesTextState.DISCONNECTED)
        assertEquals(GlassesState.G0_NOT_PAIRED, idle.state)
        assertEquals(R.string.app_home_glasses_none, idle.word)
        assertEquals(R.string.app_home_glasses_none, glassesTile(homeFacts(GlassesTextState.DISCONNECTED)).state)
    }

    @Test
    fun `connecting with no pin reads Connecting on PS-42 while the derived state stays G0`() {
        val shown = page(GlassesTextState.CONNECTING)
        assertEquals(GlassesState.G0_NOT_PAIRED, shown.state)
        assertEquals(R.string.app_home_glasses_connecting, shown.word)
        assertTrue(shown.connecting, "the bar runs")
    }

    @Test
    fun `connecting with no pin reads Connecting on the Home tile`() {
        val facts = homeFacts(GlassesTextState.CONNECTING)
        assertEquals(GlassesState.G0_NOT_PAIRED, facts.glasses, "Home derives G0 as well")
        assertEquals(R.string.app_home_glasses_connecting, glassesTile(facts).state)
        assertEquals(R.string.app_home_glasses_connecting, mirrorCardWord(facts))
    }

    @Test
    fun `connecting shows no battery line on PS-42 and none on the Home tile, even with a reading at hand`() {
        val reading = BatteryPill.Level(80, low = false, charging = false)
        val facts = pageFacts(pin = false, driver = GlassesTextState.CONNECTING).copy(battery = reading)
        assertNull(glassesPageModel(facts, forgetFailed = false).battery, "PS-42: no battery under the bar")
        val tile = HomeFacts(LinkRowState.UP, null, GlassesState.G0_NOT_PAIRED, reading, caseLevel = 24, pairing = true)
        assertEquals(emptyList<BatteryLine>(), glassesTile(tile).lines, "Home: no G and no C line")
    }

    @Test
    fun `connecting shows no mirror and no quick row on Home`() {
        val facts = homeFacts(GlassesTextState.CONNECTING)
        assertFalse(previewShown(facts.glasses), "the mirror zone and the quick row are hidden in G0")
        assertFalse(previewOn(facts.glasses))
        assertEquals(MirrorPanel.HIDDEN, mirrorCard(facts).panel)
        assertNull(mirrorCard(facts).description, "nothing for TalkBack to read about a picture")
    }

    @Test
    fun `no caption under the bar while connecting, and none for G0 idle`() {
        assertNull(page(GlassesTextState.CONNECTING).caption)
        assertNull(page(GlassesTextState.DISCONNECTED).caption)
    }

    @Test
    fun `the primary action follows the word, Cancel while connecting and Pair when idle`() {
        assertEquals(GlassesAction.CANCEL, page(GlassesTextState.CONNECTING).primary?.action)
        assertEquals(GlassesAction.PAIR, page(GlassesTextState.DISCONNECTED).primary?.action)
    }

    @Test
    fun `back to idle after a connect that ended without a pin, the words return to Not paired`() {
        val sequence = listOf(GlassesTextState.DISCONNECTED, GlassesTextState.CONNECTING, GlassesTextState.DISCONNECTED)
        val words = sequence.map { page(it).word }
        val tile = sequence.map { glassesTile(homeFacts(it)).state }
        val none = R.string.app_home_glasses_none
        val busy = R.string.app_home_glasses_connecting
        assertEquals(listOf(none, busy, none), words, "PS-42")
        assertEquals(listOf(none, busy, none), tile, "Home tile")
        assertFalse(page(GlassesTextState.DISCONNECTED).connecting, "the bar is gone")
    }

    @Test
    fun `a connect that failed reads the failure word, never Connecting and never Not paired`() {
        val failed = page(GlassesTextState.ERROR)
        assertEquals(GlassesState.G8_ERROR, failed.state)
        assertEquals(R.string.app_glasses_reason_error_short, failed.word)
        assertFalse(failed.connecting)
        assertEquals(R.string.app_glasses_reason_error_short, glassesTile(homeFacts(GlassesTextState.ERROR)).state)
    }

    private fun mirrorCardWord(facts: HomeFacts): Int = mirrorCard(facts).state
}
