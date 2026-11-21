// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** The list a number row offers: an empty one or one that is not ascending is refused (the sheet shows it in order). */
class StepLadderTest {
    @Test
    fun `a ladder that is empty or not ascending is refused`() {
        assertThrows(IllegalArgumentException::class.java) { StepLadder(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { StepLadder(listOf(10, 5)) }
        assertThrows(IllegalArgumentException::class.java) { StepLadder(listOf(5, 5, 10)) }
    }
}
