// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.g2driver.sgcs.SGCManager

/**
 * Planted negative of the bytecode rule (PageCallBytecodeTest): a class in the page package that was not compiled
 * from the main sources of `:glasses` (here: from its tests), as another module borrowing the package name would be.
 */
internal class PlantedPageNamedCaller {
    fun call(driver: SGCManager): Boolean = driver.drawLayoutBitmap("", 0, 0, 1, 1, "x", null)
}
