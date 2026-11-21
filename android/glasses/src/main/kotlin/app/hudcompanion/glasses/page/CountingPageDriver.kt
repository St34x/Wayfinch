// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.g2driver.sgcs.SceneFrame

/** A [PageDriver] with no glasses behind it (the `FakeGlasses` page): counts the frames, the mic is never intended. */
internal class CountingPageDriver : PageDriver {
    @Volatile var frames = 0
        private set

    override fun applySceneFrame(frame: SceneFrame) {
        frames++
    }

    override fun micIntended(): Boolean = false
}
