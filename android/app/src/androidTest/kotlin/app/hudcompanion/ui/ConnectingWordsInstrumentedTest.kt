// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.kit.all
import app.hudcompanion.service.GlassesController
import app.hudcompanion.service.GlassesOwner
import app.hudcompanion.shell.kit.KitProgressBar
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.ui.pages.HomeFacts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runners.MethodSorters

/**
 * QA T1.386d on the emulator: the first pairing connect (no pin, the driver CONNECTING) reads "Connecting…" on the
 * Home glasses tile (no battery line, mirror zone and quick row hidden) and on PS-42 (the bar, Cancel, no caption),
 * and the words are "Not paired" again when the connect ends. One screenshot each (`T1380SHOT t1386d-tile-...` and
 * `T1380SHOT t1386d-ps42-...` lines in logcat); the words are read from the views, not from the model.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class ConnectingWordsInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val harness = ScreenConformance()
    private val fake = FakeGlassesText()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val glasses = GlassesController({ fake }, scope) // no pin answer: the first pairing connect

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @After
    fun giveTheControllerBack() {
        GlassesOwner.install(null)
        scope.cancel()
    }

    private fun word(id: Int) = rig.target.getString(id)

    private fun startFirstPairingConnect() {
        rig.onMain {
            glasses.connect()
            fake.setState(GlassesTextState.CONNECTING)
        }
        rig.settle()
    }

    private fun ps42(): ShellActivity {
        GlassesOwner.install(glasses)
        val activity = rig.show(Viewport.REFERENCE)
        rig.open(activity, PageId.GLASSES)
        return activity
    }

    private fun texts(activity: ShellActivity): List<String> =
        rig.onMain { rig.page(activity).all<TextView>().map { it.text.toString() } }

    private fun bars(activity: ShellActivity): Int = rig.onMain { rig.page(activity).all<KitProgressBar>().size }

    @Test
    fun homeTileReadsConnectingDuringTheFirstPairingConnectWithNoMirror() {
        val activity = rig.show(Viewport.REFERENCE)
        val facts = HomeFacts(LinkRowState.UP, null, GlassesState.G0_NOT_PAIRED, BatteryPill.None, pairing = true)
        rig.onMain { checkNotNull(activity.home).render(facts) }
        rig.settle()
        val home = checkNotNull(activity.home)
        val state = rig.onMain { "${home.tile.stateView.text}" }
        val lines = rig.onMain { home.tile.lineViews.map { "${it.text}" } }
        assertEquals("Connecting…", state)
        assertEquals(word(R.string.app_home_glasses_connecting), state)
        assertEquals("no battery line", emptyList<String>(), lines)
        val hidden = rig.onMain { home.zone.visibility to home.quickRow.visibility }
        assertEquals("mirror zone and quick row gone", android.view.View.GONE to android.view.View.GONE, hidden)
        harness.inspect(activity, "t1386d-tile", Viewport.REFERENCE, logcat = true)
    }

    @Test
    fun ps42ReadsConnectingUnderTheBarWithCancelAndNoCaption() {
        startFirstPairingConnect()
        val activity = ps42()
        rig.settle()
        val seen = texts(activity)
        assertTrue("Connecting… on the card: $seen", word(R.string.app_home_glasses_connecting) in seen)
        assertFalse("no Not paired under the bar: $seen", word(R.string.app_home_glasses_none) in seen)
        assertTrue("Cancel: $seen", word(R.string.app_glasses_cancel) in seen)
        assertFalse("no Pair button while connecting: $seen", word(R.string.app_glasses_pair) in seen)
        val captions = listOf(R.string.app_glasses_disconnect_note, R.string.app_glasses_idle_note).map(::word)
        assertTrue("no caption under the bar: $seen", seen.none { it in captions })
        assertEquals("the 4 dp bar runs", 1, bars(activity))
        harness.inspect(activity, "t1386d-ps42", Viewport.REFERENCE, logcat = true)
    }

    @Test
    fun ps42ReadsNotPairedWhenIdleAndAgainWhenTheConnectEndsWithNoPin() {
        val activity = ps42()
        val idle = texts(activity)
        assertTrue("Not paired when idle: $idle", word(R.string.app_home_glasses_none) in idle)
        assertTrue("Pair glasses when idle: $idle", word(R.string.app_glasses_pair) in idle)
        assertEquals("no bar when idle", 0, bars(activity))
        startFirstPairingConnect()
        assertTrue("Connecting…: ${texts(activity)}", word(R.string.app_home_glasses_connecting) in texts(activity))
        assertEquals(1, bars(activity))
        rig.onMain { fake.setState(GlassesTextState.DISCONNECTED) }
        rig.settle()
        val after = texts(activity)
        assertTrue("back to Not paired: $after", word(R.string.app_home_glasses_none) in after)
        assertFalse("no Connecting… left: $after", word(R.string.app_home_glasses_connecting) in after)
        assertEquals("the bar is gone", 0, bars(activity))
    }
}
