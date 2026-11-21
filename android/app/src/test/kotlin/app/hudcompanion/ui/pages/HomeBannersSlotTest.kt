// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.sat.androidRoot
import app.hudcompanion.state.BannerFacts
import app.hudcompanion.state.BannerKind
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.383b: "Keep trying" hides the long-outage banner for 24 h while the offline banner stays (7.1 row 6, UX-APP-109),
 * and pins on the views, which have no JVM rig (QA looks at them on the emulator): Home fills the slot with the kit's
 * row and action banners, Try again is disabled while an attempt runs (R3-5), and the shell passes the real hooks.
 */
class HomeBannersSlotTest {
    private val day = 24 * 60 * 60 * 1_000L
    private var now = 0L
    private val banners = HomeBanners { now }

    private fun outage(): BannerFacts {
        val facts = HomeFacts(LinkRowState.UNREACHABLE, null, GlassesState.G5_CONNECTED, BatteryPill.None)
        return bannerFactsOf(facts, true, longOutage = true)
    }

    private fun kind() = banners.pick(outage(), noNetwork = false)?.kind

    @Test
    fun `Keep trying hides the long outage for 24 h and the offline banner stays`() {
        assertEquals(BannerKind.LONG_OUTAGE, kind())
        banners.keepTrying()
        now = 5_000
        assertEquals(null, kind(), "offline is not due before its 30 s")
        now = 35_000
        assertEquals(BannerKind.OFFLINE, kind())
        now = day - 1
        assertEquals(BannerKind.OFFLINE, kind(), "still hidden one ms before 24 h")
        now = day
        assertEquals(BannerKind.LONG_OUTAGE, kind(), "back after 24 h")
    }

    private fun src(path: String) = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/$path").readText()

    @Test
    fun `Home fills its banner slot with the kit banners and re-picks it on a tick`() {
        val banners = src("ui/pages/HomeBanners.kt")
        assertTrue(banners.contains("KitRowBanner("), "row banners")
        assertTrue(banners.contains("KitActionBanner("), "action banners")
        assertTrue(banners.contains("enabled = !busy"), "Try again is disabled while an attempt runs")
        val home = src("ui/pages/HomePage.kt")
        assertTrue(home.contains("BannerSlot("), "the page owns the slot")
        assertTrue(home.contains("postDelayed(tick, TICK_MS)"), "the slot is re-picked on a tick (5 s / 30 s rules)")
    }

    @Test
    fun `the shell hands Home the real hooks and opens the system notification page`() {
        assertTrue(src("ui/ShellActivity.kt").contains("ShellBannerHooks(this)"))
        val hooks = src("ui/pages/BannerHooks.kt")
        assertTrue(hooks.contains("Settings.ACTION_APP_NOTIFICATION_SETTINGS"))
        assertTrue(hooks.contains("Settings.EXTRA_APP_PACKAGE"))
    }
}
