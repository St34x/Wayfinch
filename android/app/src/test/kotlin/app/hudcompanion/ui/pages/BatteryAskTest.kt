// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** T1.450: the battery-optimisation exemption is asked once by the Glasses page (Connect), never by the service. */
class BatteryAskTest {
    @Test
    fun `the battery exemption is asked once and only when missing`() {
        assertTrue(BatteryAsk.decide(exempt = false, askedBefore = false))
        assertFalse(BatteryAsk.decide(exempt = false, askedBefore = true))
        assertFalse(BatteryAsk.decide(exempt = true, askedBefore = false))
    }

    @Test
    fun `the ask lives with the Connect action, the service only reads the exemption`() {
        val service = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/service")
        assertFalse(File(service, "BatteryAsk.kt").exists(), "the ask is back in the service package")
        val page = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages/GlassesPage.kt").readText()
        assertTrue("BatteryAsk.shouldAsk(context)" in page, "the Connect action no longer asks")
        val drops = File(service, "DropLog.kt").readText()
        assertTrue("isIgnoringBatteryOptimizations" in drops, "the service no longer reports the exemption")
    }
}
