// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.app.Activity
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The screenshots of the catalog section of the settings elements: the three pages of [KitSettingRowsFixture] shot
 * light and dark (`T1380SHOT` lines in logcat) for the side-by-side sheet. The measuring and tapping tests are in
 * [KitSettingRowsInstrumentedTest].
 */
class KitSettingPagesShotsInstrumentedTest : KitSettingRowsFixture() {
    private fun shoot(
        name: String,
        build: (Activity, KitStyle) -> PageFrame,
        viewport: Viewport,
    ) {
        pages.show(viewport, build)
        assertTrue(harness.shoot("kit-settings-$name-${viewport.label}", logcat = true).length() > 0)
    }

    private fun night() {
        display.shell("cmd uimode night yes")
        Thread.sleep(NIGHT_SETTLE_MS)
    }

    @Test
    fun theElementsPageLight() = shoot("elements-light", ::elements, Viewport.REFERENCE)

    @Test
    fun theWeatherPageLight() = shoot("weather-light", ::weather, Viewport.REFERENCE)

    @Test
    fun theBackgroundPageLight() = shoot("background-light", ::background, Viewport.REFERENCE)

    @Test
    fun theElementsPageDark() {
        night()
        shoot("elements-dark", ::elements, Viewport.REFERENCE)
    }

    @Test
    fun theWeatherPageDark() {
        night()
        shoot("weather-dark", ::weather, Viewport.REFERENCE)
    }

    @Test
    fun theBackgroundPageDark() {
        night()
        shoot("background-dark", ::background, Viewport.REFERENCE)
    }

    @Test
    fun theBackgroundPageSmallWindowFont200() = shoot("background-light", ::background, Viewport.SMALL_200)

    private companion object {
        private const val NIGHT_SETTLE_MS = 2_000L
    }
}
