// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Type
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.456 (Q23, operator 2026-11-14): the numbers and texts of the diagnostic screen, with no `android.*` type. The View
 * code reads exactly these; a number changed here or in the tokens turns the test red. Runs on the JVM only.
 */
class DiagnosticModelTest {
    @Test
    fun `sides and sections are 16 and 24 dp and the block gap 16 dp from the tokens`() {
        assertEquals(16, DiagnosticLayout.SIDE_DP)
        assertEquals(24, DiagnosticLayout.SECTION_GAP_DP)
        assertEquals(16, DiagnosticLayout.BLOCK_GAP_DP)
        assertEquals(Space.Phone.MARGIN_DP, DiagnosticLayout.SIDE_DP)
        assertEquals(Space.SECTION_DP, DiagnosticLayout.SECTION_GAP_DP)
        assertEquals(Space.Phone.M_DP, DiagnosticLayout.BLOCK_GAP_DP)
        assertEquals(Space.Phone.S_DP, DiagnosticLayout.PROBE_GAP_DP)
    }

    @Test
    fun `step gap is inside 20 to 24 dp`() {
        assertTrue(DiagnosticLayout.SECTION_GAP_DP in 20..24, "${DiagnosticLayout.SECTION_GAP_DP}")
    }

    @Test
    fun `body text is 14 to 16 sp with a normal line height`() {
        assertTrue(DiagnosticLayout.BODY_SP in 14..16, "${DiagnosticLayout.BODY_SP}")
        assertEquals(Type.Phone.BODY_SP, DiagnosticLayout.BODY_SP)
        assertEquals(Type.Phone.BODY_LINE_SP, DiagnosticLayout.BODY_LINE_SP)
        val ratio = DiagnosticLayout.BODY_LINE_SP.toDouble() / DiagnosticLayout.BODY_SP
        assertTrue(ratio in 1.2..1.6, "line height / size = $ratio")
    }

    @Test
    fun `status line is smaller than the body and uses the caption tokens`() {
        assertTrue(DiagnosticLayout.STATUS_SP < DiagnosticLayout.BODY_SP)
        assertEquals(Type.Phone.CAPTION_SP, DiagnosticLayout.STATUS_SP)
        assertEquals(Type.Phone.CAPTION_LINE_SP, DiagnosticLayout.STATUS_LINE_SP)
        assertTrue(DiagnosticLayout.STATUS_LINE_SP > DiagnosticLayout.STATUS_SP)
    }
}
