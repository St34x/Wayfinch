// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.state.AiMirror
import app.hudcompanion.state.GlassesMirror
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.MirrorAiPhase
import app.hudcompanion.uitokens.generated.Hud
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The copy's elements against the numbers measured on the operator's references (R17; pixel measurements of R07,
 * R11 frame 1 and R15, GS-4 evidence): the clock strokes are a fine dot lattice (R07 / R11: ~3 lens px pitch, strokes
 * about three dots thick) and the digit pair 0.19-0.21 of the width (the left corners after R45: MirrorCornersTest);
 * the R15 band starts in the gap after the first minutes digit and nothing under it
 * shows through. Each oracle has a planted negative it must reject (the look before this change).
 */
class MirrorCopyReferenceTest {
    private val pitch = Hud.Dot.XL_PITCH_PX
    private val width = Hud.Canvas.W_PX.toDouble()

    @Test
    fun `the clock strokes are a fine dot lattice - two px dots three px apart, three per cell`() {
        val tile = DotDigits.pair("88")
        assertEquals(emptyList<String>(), latticeFaults(tile))
        val across = (0 until pitch).filter { tile.isLit(pitch + it, 1) }
        assertEquals(ON.sorted(), across, "R07 / R11: 2 px dots on a 3 px lattice, centred in the cell")
        assertEquals(ON.sorted(), (0 until pitch).filter { tile.isLit(pitch + 1, it) }, "and down")
    }

    @Test
    fun `planted - a solid stroke and the round 8 px dot of before are rejected by the lattice oracle`() {
        val solid = PageImage(pitch, pitch, BooleanArray(pitch * pitch) { true })
        assertTrue(latticeFaults(solid).isNotEmpty(), "a solid cell is not the reference's dot lattice")
        val round = PageImage(pitch, pitch, BooleanArray(pitch * pitch) { roundDot(it % pitch, it / pitch) })
        assertTrue(latticeFaults(round).isNotEmpty(), "one round dot per cell is not the reference's look")
    }

    @Test
    fun `the digit pair is as wide as in R07 and R11, not the 0_24 of R08's highlight box`() {
        assertTrue(pairFits(DotDigits.PAIR_WIDTH_PX), "pair ${DotDigits.PAIR_WIDTH_PX / width} of the width")
        assertFalse(pairFits(PLANTED_PAIR_PX), "the olive highlight box of R08 is not the digits")
    }

    @Test
    fun `the band starts in the gap after the first minutes digit and cuts no digit in its middle`() {
        val band = CopyLayout.BAND.rect
        val minutes = CopyLayout.MINUTES.rect
        assertEquals(emptyList<Int>(), cutDigits(band.x), "R15: the first minutes digit stays whole")
        val old = Hud.Canvas.W_PX * OLD_BAND_PERCENT / PERCENT
        assertEquals(listOf(0), cutDigits(old), "planted: the old edge at 16 % cuts the first digit")
        assertTrue(band.x >= minutes.x + DotDigits.DIGIT_WIDTH_PX, "right of the first digit")
        assertTrue(band.x < minutes.x + DotDigits.DIGIT_WIDTH_PX + pitch, "inside the gap column")
    }

    @Test
    fun `listening shows the whole first minutes digit and hides the lower part of the second, as R15`() {
        val ai = AiMirror(MirrorAiPhase.LISTENING)
        val mirror = GlassesMirror(link = GlassesState.G5_CONNECTED, widgets = listOf("w"), ai = ai)
        val status = MirrorStatus(battery = 50, unread = null, temperature = null)
        val picture = mirrorCopy(mirror, MirrorClock("d", "88", "88"), status) { "s$it" }
        val shown = picture.images.getValue(CopyLayout.MINUTES.id)
        val full = DotDigits.pair("88")
        val first = { tile: PageImage -> lit(tile).filter { (x, _) -> x < DotDigits.DIGIT_WIDTH_PX } }
        assertEquals(first(full), first(shown), "every dot of the first minutes digit shows")
        assertTrue(lit(shown).size < lit(full).size, "the band covers the lower part of the second digit")
    }

    /** Pixels of a lit xl cell that break the lattice: a lit pixel off the lattice, or an unlit one on it. */
    private fun latticeFaults(tile: PageImage): List<String> {
        val cells = (0 until tile.width / pitch).flatMap { c -> (0 until tile.height / pitch).map { r -> c to r } }
        val lit = cells.filter { (c, r) -> offsets().any { (x, y) -> tile.isLit(c * pitch + x, r * pitch + y) } }
        if (lit.isEmpty()) return listOf("no lit cell")
        return lit.flatMap { (c, r) -> cellFaults(tile, c, r) }
    }

    private fun cellFaults(
        tile: PageImage,
        c: Int,
        r: Int,
    ): List<String> =
        offsets()
            .filter { (x, y) -> tile.isLit(c * pitch + x, r * pitch + y) != (x in ON && y in ON) }
            .map { (x, y) -> "cell $c,$r at $x,$y" }

    private fun offsets(): List<Pair<Int, Int>> = (0 until pitch).flatMap { y -> (0 until pitch).map { x -> x to y } }

    /** R07 measured 0.19 of the width (67-70 of 362 px), R11 frame 1 0.21 (87 of 416 px). */
    private fun pairFits(px: Int): Boolean = px / width in PAIR_MIN..PAIR_MAX

    /** The minutes digits (0, 1) that have ink on both sides of a band edge at canvas [x] (digits "88"). */
    private fun cutDigits(x: Int): List<Int> {
        val minutes = CopyLayout.MINUTES.rect
        val ink = lit(DotDigits.pair("88")).map { it.first }.toSet()
        val step = DotDigits.DIGIT_WIDTH_PX + pitch
        return (0..1).filter { d ->
            val cols = ink.filter { it in d * step until d * step + DotDigits.DIGIT_WIDTH_PX }.map { it + minutes.x }
            cols.any { it < x } && cols.any { it >= x }
        }
    }

    private fun lit(tile: PageImage): List<Pair<Int, Int>> =
        (0 until tile.height).flatMap { y -> (0 until tile.width).filter { tile.isLit(it, y) }.map { it to y } }

    /** The look before this change: one round dot of 8 px in the 10 px cell. */
    private fun roundDot(
        x: Int,
        y: Int,
    ): Boolean {
        val dx = x + HALF - pitch / 2f
        val dy = y + HALF - pitch / 2f
        return dx * dx + dy * dy <= RADIUS2
    }

    private companion object {
        /** The lit offsets of the lattice in one 10 px cell: 2 px dots, 3 px apart, 1 px margin (R07 / R11). */
        val ON = setOf(1, 2, 4, 5, 7, 8)
        const val PERCENT = 100
        const val OLD_BAND_PERCENT = 16
        const val PLANTED_PAIR_PX = 138
        const val PAIR_MIN = 0.185
        const val PAIR_MAX = 0.21
        const val HALF = 0.5f
        const val RADIUS2 = 16f
    }
}
