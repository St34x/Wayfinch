// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conformance

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * T1.380 on the pilot screens as built today (Settings, About, Enrolment) at the four viewports of
 * UX-APP-103 / UX-APP-113. The harness measures the real screens and the result is pinned in [KNOWN]: the rules each
 * screen breaks today (T1.380 records the gaps, it does not fix the screens). A screen task that fixes a gap makes
 * this test red until its entry is trimmed; a NEW kind of break on any screen is red at once.
 */
class PilotScreensConformanceInstrumentedTest : PilotScreenRig() {
    @get:Rule val display = DisplayRig()

    private fun check(viewport: Viewport) {
        val reports = reports(display, viewport)
        reports.forEach { (screen, report) ->
            val expected = KNOWN.getValue("$screen ${viewport.label}")
            assertEquals(report.summary(), expected, report.findings.map { it.rule }.toSet())
        }
    }

    @Test
    fun at412x915() = check(Viewport.REFERENCE)

    @Test
    fun at360x640() = check(Viewport.SMALL)

    @Test
    fun at412x915Font200() = check(Viewport.REFERENCE_200)

    @Test
    fun at360x640Font200() = check(Viewport.SMALL_200)

    private companion object {
        val SIZE = ConformanceRule.TARGET_SIZE
        val GAP = ConformanceRule.NEIGHBOUR_GAP
        val CUT = ConformanceRule.TEXT_CUT

        /**
         * (T1.383a: the old Home, the Prototype screen, is no longer pinned here: the shell Home conforms.) Settings:
         * the switches are 27 dp high (35 at 200 %) and at 360 x 640 / 200 % the last hint is cut off; T1.456 put
         * 16 dp between its controls, so none of them touches another. About breaks no rule since T1.456.
         * Enrolment: the paste field is 45.5 dp and touches the Paste button.
         * No screen breaks the 16 dp margin; the enrolment button stays on screen at 360 x 640 / 200 %.
         */
        val KNOWN: Map<String, Set<ConformanceRule>> =
            Viewport.ALL
                .flatMap { viewport ->
                    val large = viewport.fontScale > 1f
                    val cut = if (viewport == Viewport.SMALL_200) setOf(CUT) else emptySet()
                    listOf(
                        "settings ${viewport.label}" to setOf(SIZE) + cut,
                        "about ${viewport.label}" to emptySet<ConformanceRule>(),
                        "enrol ${viewport.label}" to if (large) setOf(GAP) else setOf(SIZE, GAP),
                    )
                }.toMap()
    }
}
