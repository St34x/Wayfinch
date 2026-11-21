// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.plant

import app.hudcompanion.g2driver.sgcs.SGCManager
import app.hudcompanion.g2driver.sgcs.SceneFrame

/** Planted negatives of the bytecode rule (PageCallBytecodeTest): driver scene calls outside the page package. */
internal class PlantedSceneCaller {
    fun call(driver: SGCManager): Boolean = driver.displayBitmap("", 0, 0, 1, 1)

    fun reference(): (SGCManager, SceneFrame) -> Unit = SGCManager::applySceneFrame

    fun containers(driver: SGCManager) {
        driver.sendPositionedText("", 0, 0, 1, 40, 0, 0)
        driver.sendText("")
        driver.sendDoubleTextWall("", "")
        driver.sendTextWall("")
        driver.clearDisplay()
    }
}
