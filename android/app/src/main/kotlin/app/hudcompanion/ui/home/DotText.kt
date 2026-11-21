// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

/**
 * The small dot-matrix text and the two corner glyphs of the phone's copy of the glasses dashboard (MIRROR-DASH,
 * reference R45: the date, the `G` of the battery, the temperature and the unread count are written in a pixel font;
 * a cloud and a bell sit in the bottom corners). The cell grids are this project's own dot-matrix set, drawn from
 * scratch for T1.252 (`dotmatrix.glyphs.json`, size `s` and its icons; generic 5 x 7 convention), the same set the
 * clock digits of [DotDigits] come from; no vendor font, bitmap or asset is read. Only the characters the copy writes
 * are kept: digits, `-`, the letters of the English weekday names (the glasses' system language, R37), `G`, `c` and
 * `f` (WEATHER-PHONE: the Fahrenheit unit).
 * Every glyph has the seven rows of the caps (none of these letters has a descender). Phone only.
 */
internal object DotText {
    /**
     * The cell rows of [text] (`#` lit): glyphs one empty column apart, a space three empty columns; a character the
     * set does not hold leaves an empty glyph-wide gap (never a wrong letter).
     */
    fun text(text: String): List<String> {
        val parts =
            text.map { char ->
                when (char) {
                    ' ' -> List(ROWS) { BLANK.repeat(SPACE_COLS) }
                    else -> glyph(char) ?: List(ROWS) { BLANK.repeat(GLYPH_COLS) }
                }
            }
        return List(ROWS) { row -> parts.joinToString(BLANK) { it[row] } }
    }

    /** The bell of the unread count (T1.252 set, icon `bell`, 9 x 9 cells). */
    val BELL: List<String> =
        listOf(
            "....#....",
            "...###...",
            "..#...#..",
            "..#...#..",
            "..#...#..",
            ".#.....#.",
            ".#.....#.",
            "#########",
            "...###...",
        )

    /**
     * The cloud of the weather: the T1.252 set's `cloud` (11 x 5 cells, filled) in its outline form (only the cells of
     * the filled glyph that touch its edge or an unlit cell), the set's own off / on convention of the kit icons; R45
     * draws an outline cloud (the filled one reads as a solid lump at mirror size, emulator capture).
     */
    val CLOUD: List<String> =
        listOf(
            "...####....",
            ".##....###.",
            "#.........#",
            "#.........#",
            ".#########.",
        )

    private fun glyph(char: Char): List<String>? = char.digitToIntOrNull()?.let { DotDigits.GRIDS[it] } ?: LETTERS[char]

    /** The letters and signs of the set the copy writes (T1.252 `s` size, caps rows only). */
    private val LETTERS: Map<Char, List<String>> =
        mapOf(
            '-' to listOf(".....", ".....", ".....", "###..", ".....", ".....", "....."),
            'F' to listOf("#####", "#....", "#....", "####.", "#....", "#....", "#...."),
            'G' to listOf(".###.", "#...#", "#....", "#.###", "#...#", "#...#", ".####"),
            'M' to listOf("#...#", "##.##", "#.#.#", "#.#.#", "#...#", "#...#", "#...#"),
            'S' to listOf(".####", "#....", "#....", ".###.", "....#", "....#", "####."),
            'T' to listOf("#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."),
            'W' to listOf("#...#", "#...#", "#...#", "#.#.#", "#.#.#", "##.##", "#...#"),
            'a' to listOf(".....", ".....", ".###.", "....#", ".####", "#...#", ".####"),
            'c' to listOf(".....", ".....", ".###.", "#...#", "#....", "#...#", ".###."),
            'd' to listOf("....#", "....#", ".##.#", "#..##", "#...#", "#...#", ".####"),
            'e' to listOf(".....", ".....", ".###.", "#...#", "#####", "#....", ".###."),
            'f' to listOf("..##.", ".#..#", ".#...", "###..", ".#...", ".#...", ".#..."),
            'h' to listOf("#....", "#....", "#.##.", "##..#", "#...#", "#...#", "#...#"),
            'i' to listOf("..#..", ".....", ".##..", "..#..", "..#..", "..#..", ".###."),
            'n' to listOf(".....", ".....", "#.##.", "##..#", "#...#", "#...#", "#...#"),
            'o' to listOf(".....", ".....", ".###.", "#...#", "#...#", "#...#", ".###."),
            'r' to listOf(".....", ".....", "#.##.", "##..#", "#....", "#....", "#...."),
            't' to listOf(".#...", ".#...", "###..", ".#...", ".#...", ".#..#", "..##."),
            'u' to listOf(".....", ".....", "#...#", "#...#", "#...#", "#..##", ".##.#"),
        )
}

private const val ROWS = 7
private const val GLYPH_COLS = 5
private const val SPACE_COLS = 3
private const val BLANK = "."
