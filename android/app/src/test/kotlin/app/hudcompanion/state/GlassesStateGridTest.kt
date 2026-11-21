// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.glasses.text.GlassesTextState.CONNECTED
import app.hudcompanion.glasses.text.GlassesTextState.CONNECTING
import app.hudcompanion.glasses.text.GlassesTextState.DISCONNECTED
import app.hudcompanion.glasses.text.GlassesTextState.ERROR
import app.hudcompanion.glasses.text.GlassesTextState.RELEASED
import app.hudcompanion.state.PairFailure.CONNECT_FAILED
import app.hudcompanion.state.PairFailure.SAVE_REFUSED
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The derived glasses state against an independent row list of `21-flows-device.md` 3.1, over every combination of
 * the facts (8640), plus the no-pin and with-pin situations named one by one.
 */
class GlassesStateGridTest {
    private val flags = listOf(false, true)
    private val low = BatteryPill.Level(12, low = true, charging = false)
    private val fine = BatteryPill.Level(60, low = false, charging = false)

    private fun <T> List<GlassesFacts>.expand(
        values: List<T>,
        set: GlassesFacts.(T) -> GlassesFacts,
    ) = flatMap { facts -> values.map { facts.set(it) } }

    private fun grid(): List<GlassesFacts> =
        listOf(GlassesFacts(false, false, false, false, false, DISCONNECTED))
            .expand(flags) { copy(pinStored = it) }
            .expand(flags) { copy(linkWish = it) }
            .expand(flags) { copy(glassesWish = it) }
            .expand(flags) { copy(permissionGranted = it) }
            .expand(flags) { copy(adapterOn = it) }
            .expand(GlassesTextState.entries) { copy(driver = it) }
            .expand(listOf<PairFailure?>(null) + PairFailure.entries) { copy(pairFailure = it) }
            .expand(flags) { copy(charging = it) }
            .expand(listOf<Boolean?>(null, false, true)) { copy(inCase = it) }
            .expand(listOf(BatteryPill.None, low, fine)) { copy(battery = it) }

    /** The ruling's table, row by row; the first row whose condition holds wins. */
    private fun expected(facts: GlassesFacts): GlassesState {
        val liveConnect = facts.driver == CONNECTING || facts.driver == CONNECTED
        val noPin = !facts.pinStored
        val rows =
            listOf(
                (noPin && (facts.pairFailure == null || liveConnect)) to GlassesState.G0_NOT_PAIRED,
                (noPin && facts.pairFailure == SAVE_REFUSED) to GlassesState.G7_SAVE_FAILED,
                (noPin && facts.pairFailure == CONNECT_FAILED) to GlassesState.G8_ERROR,
                !facts.linkWish to GlassesState.G1_LINK_OFF,
                !facts.permissionGranted to GlassesState.G2_NO_PERMISSION,
                !facts.adapterOn to GlassesState.G3_BLUETOOTH_OFF,
                (facts.driver == CONNECTING) to GlassesState.G4_CONNECTING,
                (facts.driver == CONNECTED) to expectedConnected(facts),
                facts.glassesWish to GlassesState.G6_AWAY,
                true to GlassesState.G9_PAIRED_IDLE,
            )
        return rows.first { it.first }.second
    }

    private fun expectedConnected(facts: GlassesFacts): GlassesState {
        val isLow = (facts.battery as? BatteryPill.Level)?.low == true
        return when {
            facts.charging -> GlassesState.G5D_CHARGING_IN_CASE
            facts.inCase == true -> GlassesState.G5C_IN_CASE
            isLow -> GlassesState.G5L_LOW_BATTERY
            else -> GlassesState.G5_CONNECTED
        }
    }

    @Test
    fun `every combination of the facts gives the state of the ruling`() {
        val all = grid()
        assertEquals(8640, all.size)
        val wrong = all.filter { deriveGlassesState(it) != expected(it) }
        assertTrue(wrong.isEmpty(), "${wrong.size} differ, first: ${wrong.firstOrNull()}")
        assertEquals(GlassesState.entries.toSet(), all.map { deriveGlassesState(it) }.toSet())
    }

    @Test
    fun `without a pin only G0, G7 and G8 come out, whatever permission, adapter, wish and driver say`() {
        val noPin = setOf(GlassesState.G0_NOT_PAIRED, GlassesState.G7_SAVE_FAILED, GlassesState.G8_ERROR)
        grid().filter { !it.pinStored }.forEach { assertTrue(deriveGlassesState(it) in noPin, "$it") }
    }

    @Test
    fun `without a pin a held failure decides, and only a live connect hides it`() {
        val held =
            mapOf(
                null to GlassesState.G0_NOT_PAIRED,
                SAVE_REFUSED to GlassesState.G7_SAVE_FAILED,
                CONNECT_FAILED to GlassesState.G8_ERROR,
            )
        val all = grid().filter { !it.pinStored }
        held.forEach { (failure, state) ->
            all.filter { it.pairFailure == failure }.forEach {
                val live = it.driver == CONNECTING || it.driver == CONNECTED
                val want = if (live) GlassesState.G0_NOT_PAIRED else state
                assertEquals(want, deriveGlassesState(it), "$it")
            }
        }
    }

    @Test
    fun `no pin, no permission or Bluetooth off during the first pairing stays G0`() {
        val first = GlassesFacts(false, true, true, true, true, DISCONNECTED)
        listOf(first.copy(permissionGranted = false), first.copy(adapterOn = false)).forEach { facts ->
            GlassesTextState.entries.forEach {
                assertEquals(GlassesState.G0_NOT_PAIRED, deriveGlassesState(facts.copy(driver = it)), "$facts $it")
            }
        }
    }

    @Test
    fun `no pin, a connect that fails and then lives again is G0 while it runs and G8 or G7 when it ends`() {
        val failed = GlassesFacts(false, true, true, true, true, ERROR, pairFailure = CONNECT_FAILED)
        assertEquals(GlassesState.G8_ERROR, deriveGlassesState(failed))
        assertEquals(GlassesState.G0_NOT_PAIRED, deriveGlassesState(failed.copy(driver = CONNECTING)))
        assertEquals(GlassesState.G8_ERROR, deriveGlassesState(failed.copy(driver = RELEASED)))
        assertEquals(GlassesState.G7_SAVE_FAILED, deriveGlassesState(failed.copy(pairFailure = SAVE_REFUSED)))
        assertEquals(GlassesState.G0_NOT_PAIRED, deriveGlassesState(failed.copy(pairFailure = null)))
    }

    @Test
    fun `with a pin every away driver state is G6 or G9 and never G8, with any held failure`() {
        val ok = GlassesFacts(true, true, true, true, true, DISCONNECTED)
        val failures = listOf<PairFailure?>(null) + PairFailure.entries
        failures.forEach { failure ->
            listOf(DISCONNECTED, ERROR, RELEASED).forEach { driver ->
                val facts = ok.copy(driver = driver, pairFailure = failure)
                assertEquals(GlassesState.G6_AWAY, deriveGlassesState(facts), "$facts")
                val idle = deriveGlassesState(facts.copy(glassesWish = false))
                assertEquals(GlassesState.G9_PAIRED_IDLE, idle, "$facts")
            }
        }
    }

    @Test
    fun `with a pin nothing is G0, G7 or G8 and the glasses area stays`() {
        val gone = setOf(GlassesState.G0_NOT_PAIRED, GlassesState.G7_SAVE_FAILED, GlassesState.G8_ERROR)
        grid().filter { it.pinStored }.forEach {
            val state = deriveGlassesState(it)
            assertFalse(state in gone, "$it")
            assertTrue(state.hasPairedGlasses, "$it")
        }
        grid().filter { !it.pinStored }.forEach { assertFalse(deriveGlassesState(it).hasPairedGlasses, "$it") }
    }

    @Test
    fun `the helpers agree with the grid, connected family and in case`() {
        val inCase = setOf(GlassesState.G5C_IN_CASE, GlassesState.G5D_CHARGING_IN_CASE)
        grid().forEach {
            val state = deriveGlassesState(it)
            val up = it.pinStored && it.linkWish && it.permissionGranted && it.adapterOn && it.driver == CONNECTED
            assertEquals(up, state.isConnected, "$it")
            assertEquals(state in inCase, state.isInCase, "$it")
        }
    }
}
