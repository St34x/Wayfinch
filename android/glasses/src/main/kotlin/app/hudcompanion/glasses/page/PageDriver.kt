// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.g2driver.sgcs.SGCManager
import app.hudcompanion.g2driver.sgcs.SceneFrame

/**
 * The one scene call [G2Page] makes, plus the driver's mic intent. Deliberately no mic method: the page never arms,
 * restarts or stops the mic (the capture class of T1.27a owns those calls).
 */
internal interface PageDriver {
    /** Hands one frame to the driver, which applies it on its display scope with at most one page rebuild. */
    fun applySceneFrame(frame: SceneFrame)

    /**
     * True while the driver's mic intent is on. Every page rebuild ends in the driver's own re-arm from this intent
     * (`G2.kt` `rebuildState` -> `restartMicIfAlreadyEnabled`), so the page sends nothing while it is on.
     */
    fun micIntended(): Boolean

    /** Closes our page (`0xE0:9` shutdown, the link stays) so the firmware shows its own dashboard (T1.441). */
    fun closePage() = Unit // test drivers without a screen keep this
}

/** [PageDriver] over the vendored driver (a `G2`, typed as its base class). */
internal class G2PageDriver(
    private val driver: SGCManager,
) : PageDriver {
    override fun applySceneFrame(frame: SceneFrame) = driver.applySceneFrame(frame)

    override fun micIntended(): Boolean = DeviceStore.get(MIC_CATEGORY, MIC_KEY) as? Boolean ?: false

    // `G2.showDashboard`: the shutdown frame; its depth poke on `0x09:1` is no longer sent (hunk H15, T1.462)
    override fun closePage() = driver.showDashboard()

    private companion object {
        /** The key the driver keeps its mic intent under (`G2.kt` `setMicEnabled`, `restartMic`). */
        const val MIC_CATEGORY = "glasses"
        const val MIC_KEY = "micEnabled"
    }
}

/**
 * Initial content of every declared image box: a 1 x 1 black 24-bit BMP (black is unlit on the lens). The driver
 * stretches it over the box, so a declared tile is blank until its first upload (T1.90).
 */
internal const val BLANK_TILE_BASE64 =
    "Qk06AAAAAAAAADYAAAAoAAAAAQAAAAEAAAABABgAAAAAAAQAAAATCwAAEwsAAAAAAAAAAAAAAAAAAA=="
