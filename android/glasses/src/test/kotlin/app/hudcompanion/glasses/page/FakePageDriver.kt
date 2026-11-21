// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.g2driver.sgcs.SceneFrame

/** Records every scene frame; [mic] stands for the driver's mic intent. */
internal class FakePageDriver(
    var mic: Boolean = false,
) : PageDriver {
    val frames = mutableListOf<SceneFrame>()

    /** Runs inside every [applySceneFrame], as an inline display scope would (the gate sees the frame there). */
    var onFrame: () -> Unit = {}

    override fun applySceneFrame(frame: SceneFrame) {
        frames += frame
        onFrame()
    }

    override fun micIntended(): Boolean = mic

    var closes = 0

    override fun closePage() {
        closes++
    }
}

/** Layouts of the tests: the v1 Home shape (three borderless text boxes, four tiles on the face side). */
internal object Layouts {
    fun rect(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
    ) = PageRect(x, y, width, height)

    val home =
        PageLayout(
            texts =
                listOf(
                    TextBox("dots", rect(0, 0, 376, 40)),
                    TextBox("card", rect(0, 40, 376, 200)),
                    TextBox("pop", rect(0, 199, 376, 89)),
                ),
            images =
                listOf(
                    ImageBox("hh", rect(376, 0, 200, 100)),
                    ImageBox("mm", rect(376, 100, 200, 100)),
                    ImageBox("date", rect(376, 200, 100, 44)),
                    ImageBox("batt", rect(476, 200, 100, 44)),
                ),
        )

    /** Six text boxes and no image: the most the driver's text pool holds. */
    val sixTexts = PageLayout((0 until 6).map { TextBox("t$it", rect(0, it * 48, 576, 48)) })
}
