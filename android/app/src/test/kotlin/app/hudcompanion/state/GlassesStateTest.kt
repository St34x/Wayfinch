// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.state.PairFailure.CONNECT_FAILED
import app.hudcompanion.state.PairFailure.SAVE_REFUSED
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.381b: the derived glasses state G0-G9 (+ G5c / G5d / G5L), first matching row wins. */
class GlassesStateTest {
    /** Everything fine and connected: G5. Each test changes only the facts it is about. */
    private val healthy =
        GlassesFacts(
            pinStored = true,
            linkWish = true,
            glassesWish = true,
            permissionGranted = true,
            adapterOn = true,
            driver = GlassesTextState.CONNECTED,
        )

    private fun state(facts: GlassesFacts) = deriveGlassesState(facts)

    @Test
    fun `every row of the table`() {
        val lowPill = BatteryPill.Level(12, low = true, charging = false)
        val table =
            listOf(
                healthy.copy(pinStored = false) to GlassesState.G0_NOT_PAIRED,
                healthy.copy(linkWish = false) to GlassesState.G1_LINK_OFF,
                healthy.copy(permissionGranted = false) to GlassesState.G2_NO_PERMISSION,
                healthy.copy(adapterOn = false) to GlassesState.G3_BLUETOOTH_OFF,
                healthy.copy(driver = GlassesTextState.CONNECTING) to GlassesState.G4_CONNECTING,
                healthy to GlassesState.G5_CONNECTED,
                healthy.copy(inCase = true) to GlassesState.G5C_IN_CASE,
                healthy.copy(charging = true) to GlassesState.G5D_CHARGING_IN_CASE,
                healthy.copy(battery = lowPill) to GlassesState.G5L_LOW_BATTERY,
                healthy.copy(driver = GlassesTextState.DISCONNECTED) to GlassesState.G6_AWAY,
                healthy.copy(pinStored = false, driver = GlassesTextState.DISCONNECTED, pairFailure = SAVE_REFUSED) to
                    GlassesState.G7_SAVE_FAILED,
                healthy.copy(pinStored = false, driver = GlassesTextState.ERROR, pairFailure = CONNECT_FAILED) to
                    GlassesState.G8_ERROR,
                healthy.copy(driver = GlassesTextState.DISCONNECTED, glassesWish = false) to
                    GlassesState.G9_PAIRED_IDLE,
            )
        table.forEach { (facts, expected) -> assertEquals(expected, state(facts), "$facts") }
        assertEquals(GlassesState.entries.toSet(), table.map { it.second }.toSet(), "every state is in the table")
    }

    @Test
    fun `no pin beats every later row`() {
        val allWrong =
            healthy.copy(
                pinStored = false,
                linkWish = false,
                glassesWish = false,
                permissionGranted = false,
                adapterOn = false,
                driver = GlassesTextState.ERROR,
            )
        assertEquals(GlassesState.G0_NOT_PAIRED, state(allWrong))
        assertEquals(GlassesState.G0_NOT_PAIRED, state(allWrong.copy(driver = GlassesTextState.CONNECTED)))
    }

    @Test
    fun `link wish beats permission, adapter and driver`() {
        val facts =
            healthy.copy(
                linkWish = false,
                permissionGranted = false,
                adapterOn = false,
                driver = GlassesTextState.CONNECTED,
            )
        assertEquals(GlassesState.G1_LINK_OFF, state(facts))
        assertEquals(GlassesState.G1_LINK_OFF, state(facts.copy(glassesWish = false)))
    }

    @Test
    fun `permission beats adapter and driver, even with the glasses wish off`() {
        val facts = healthy.copy(permissionGranted = false, adapterOn = false, driver = GlassesTextState.ERROR)
        assertEquals(GlassesState.G2_NO_PERMISSION, state(facts))
        assertEquals(GlassesState.G2_NO_PERMISSION, state(facts.copy(glassesWish = false)))
    }

    @Test
    fun `adapter off beats the driver state`() {
        GlassesTextState.entries.forEach {
            assertEquals(GlassesState.G3_BLUETOOTH_OFF, state(healthy.copy(adapterOn = false, driver = it)), "$it")
        }
    }

    @Test
    fun `with a pin the away driver states are G6 with the wish and G9 without, never G8`() {
        listOf(GlassesTextState.DISCONNECTED, GlassesTextState.ERROR, GlassesTextState.RELEASED).forEach {
            assertEquals(GlassesState.G6_AWAY, state(healthy.copy(driver = it)), "$it, wish set")
            assertEquals(GlassesState.G9_PAIRED_IDLE, state(healthy.copy(driver = it, glassesWish = false)), "$it")
        }
    }

    @Test
    fun `a stale pairing failure with a pin is ignored`() {
        PairFailure.entries.forEach { failure ->
            val away = GlassesTextState.entries - GlassesTextState.CONNECTING - GlassesTextState.CONNECTED
            away.forEach {
                val facts = healthy.copy(driver = it, pairFailure = failure)
                assertEquals(GlassesState.G6_AWAY, state(facts), "$failure $it")
                assertEquals(GlassesState.G9_PAIRED_IDLE, state(facts.copy(glassesWish = false)), "$failure $it")
            }
            assertEquals(GlassesState.G5_CONNECTED, state(healthy.copy(pairFailure = failure)), "$failure")
        }
    }

    @Test
    fun `connecting and connected do not depend on the glasses wish`() {
        assertEquals(
            GlassesState.G4_CONNECTING,
            state(healthy.copy(driver = GlassesTextState.CONNECTING, glassesWish = false)),
        )
        assertEquals(GlassesState.G5_CONNECTED, state(healthy.copy(glassesWish = false)))
    }

    @Test
    fun `no pin and no failure is G0 whatever else is wrong or going on`() {
        val none = healthy.copy(pinStored = false)
        listOf(
            none.copy(linkWish = false),
            none.copy(permissionGranted = false),
            none.copy(adapterOn = false),
            none.copy(driver = GlassesTextState.CONNECTING),
            none.copy(driver = GlassesTextState.CONNECTED),
            none.copy(driver = GlassesTextState.ERROR, glassesWish = false),
        ).forEach { assertEquals(GlassesState.G0_NOT_PAIRED, state(it), "$it") }
    }

    @Test
    fun `a first pairing that left no pin shows G7 or G8, not Not paired`() {
        val first = healthy.copy(pinStored = false, driver = GlassesTextState.DISCONNECTED, glassesWish = false)
        assertEquals(GlassesState.G7_SAVE_FAILED, state(first.copy(pairFailure = SAVE_REFUSED)))
        assertEquals(GlassesState.G8_ERROR, state(first.copy(pairFailure = CONNECT_FAILED)))
        assertEquals(GlassesState.G0_NOT_PAIRED, state(first))
    }

    @Test
    fun `a held failure without a pin beats the earlier G1-G3 rows`() {
        val failed = healthy.copy(pinStored = false, driver = GlassesTextState.ERROR)
        PairFailure.entries.forEach { failure ->
            val expected = if (failure == SAVE_REFUSED) GlassesState.G7_SAVE_FAILED else GlassesState.G8_ERROR
            val facts = failed.copy(pairFailure = failure)
            assertEquals(expected, state(facts), "$failure")
            assertEquals(expected, state(facts.copy(linkWish = false)), "$failure, link off")
            assertEquals(expected, state(facts.copy(permissionGranted = false)), "$failure, no permission")
            assertEquals(expected, state(facts.copy(adapterOn = false)), "$failure, adapter off")
        }
    }

    @Test
    fun `a live first connect beats a held failure`() {
        PairFailure.entries.forEach { failure ->
            val failed = healthy.copy(pinStored = false, pairFailure = failure)
            listOf(GlassesTextState.CONNECTING, GlassesTextState.CONNECTED).forEach {
                assertEquals(GlassesState.G0_NOT_PAIRED, state(failed.copy(driver = it)), "$failure $it")
            }
        }
    }

    @Test
    fun `hasPairedGlasses is false exactly for G0, G7 and G8`() {
        val noPin = setOf(GlassesState.G0_NOT_PAIRED, GlassesState.G7_SAVE_FAILED, GlassesState.G8_ERROR)
        GlassesState.entries.forEach { assertEquals(it !in noPin, it.hasPairedGlasses, "$it") }
    }

    @Test
    fun `G7 and G8 are reachable only without a pin, and hasPairedGlasses follows the pin`() {
        val all = allCombinations()
        assertEquals(FLAG_ROWS * (1 + PairFailure.entries.size) * GlassesTextState.entries.size, all.size)
        all.forEach { facts ->
            val derived = state(facts)
            if (derived == GlassesState.G7_SAVE_FAILED || derived == GlassesState.G8_ERROR) {
                assertFalse(facts.pinStored, "$facts")
            }
            assertEquals(facts.pinStored, derived.hasPairedGlasses, "$facts")
        }
        val reached = all.map { state(it) }.toSet()
        assertTrue(GlassesState.G7_SAVE_FAILED in reached && GlassesState.G8_ERROR in reached)
    }

    /** Pin, link wish, glasses wish, permission, adapter (32 rows), failure (none or either), every driver state. */
    private fun allCombinations(): List<GlassesFacts> {
        val failures = listOf<PairFailure?>(null) + PairFailure.entries
        return (0 until FLAG_ROWS).flatMap { bits ->
            val on = List(FLAG_COUNT) { (bits shr it) and 1 == 1 }
            failures.flatMap { failure ->
                GlassesTextState.entries.map { driver ->
                    GlassesFacts(on[0], on[1], on[2], on[3], on[4], driver, pairFailure = failure)
                }
            }
        }
    }

    private companion object {
        const val FLAG_COUNT = 5
        const val FLAG_ROWS = 1 shl FLAG_COUNT
    }

    // --- in case (mockups round 3, operator decisions 2026-11-05) ---

    @Test
    fun `charging alone reads as charging in case until the in-case flag is proven`() {
        assertEquals(GlassesState.G5D_CHARGING_IN_CASE, state(healthy.copy(charging = true)))
        assertEquals(GlassesState.G5D_CHARGING_IN_CASE, state(healthy.copy(charging = true, inCase = null)))
        assertEquals(GlassesState.G5D_CHARGING_IN_CASE, state(healthy.copy(charging = true, inCase = false)))
    }

    @Test
    fun `in case without charging is modelled but nothing reaches it while the flag is unknown`() {
        assertEquals(GlassesState.G5C_IN_CASE, state(healthy.copy(inCase = true)))
        assertEquals(GlassesState.G5_CONNECTED, state(healthy.copy(inCase = null)))
        assertEquals(GlassesState.G5_CONNECTED, state(healthy.copy(inCase = false)))
    }

    @Test
    fun `charging beats the in-case flag and the low pill`() {
        val low = BatteryPill.Level(12, low = true, charging = false)
        assertEquals(GlassesState.G5D_CHARGING_IN_CASE, state(healthy.copy(charging = true, inCase = true)))
        assertEquals(GlassesState.G5D_CHARGING_IN_CASE, state(healthy.copy(charging = true, battery = low)))
    }

    @Test
    fun `in case beats low, and low shows only when connected and not charging`() {
        val low = BatteryPill.Level(12, low = true, charging = false)
        assertEquals(GlassesState.G5C_IN_CASE, state(healthy.copy(inCase = true, battery = low)))
        assertEquals(GlassesState.G5L_LOW_BATTERY, state(healthy.copy(battery = low)))
        assertEquals(GlassesState.G6_AWAY, state(healthy.copy(battery = low, driver = GlassesTextState.DISCONNECTED)))
        assertEquals(GlassesState.G5_CONNECTED, state(healthy.copy(battery = BatteryPill.Level(40, false, false))))
        assertEquals(GlassesState.G5_CONNECTED, state(healthy.copy(battery = BatteryPill.None)))
    }

    @Test
    fun `charge or case flags do not matter when the link is not up`() {
        val away = healthy.copy(driver = GlassesTextState.DISCONNECTED, charging = true, inCase = true)
        assertEquals(GlassesState.G6_AWAY, state(away))
        assertEquals(GlassesState.G4_CONNECTING, state(away.copy(driver = GlassesTextState.CONNECTING)))
    }

    @Test
    fun `connected family and in-case helpers`() {
        val connected =
            setOf(
                GlassesState.G5_CONNECTED,
                GlassesState.G5C_IN_CASE,
                GlassesState.G5D_CHARGING_IN_CASE,
                GlassesState.G5L_LOW_BATTERY,
            )
        GlassesState.entries.forEach { assertEquals(it in connected, it.isConnected, "$it") }
        GlassesState.entries.forEach {
            val inCase = it == GlassesState.G5C_IN_CASE || it == GlassesState.G5D_CHARGING_IN_CASE
            assertEquals(inCase, it.isInCase, "$it")
        }
    }

    @Test
    fun `ids are the short names and never a driver word`() {
        val ids = GlassesState.entries.map { it.id }
        assertEquals(
            listOf("G0", "G1", "G2", "G3", "G4", "G5", "G5c", "G5d", "G5L", "G6", "G7", "G8", "G9"),
            ids,
        )
        assertEquals(ids.size, ids.toSet().size)
        val driverWords = GlassesTextState.entries.map { it.name }
        ids.forEach { id -> assertFalse(driverWords.any { id.contains(it) }, id) }
        assertTrue(ids.all { it.length <= 3 })
    }
}
