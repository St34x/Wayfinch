// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.shell.kit.KitField
import app.hudcompanion.shell.kit.KitStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

private const val SHOT_TAG = "cs-shot"
private const val PNG_QUALITY = 100
private const val CHUNK = 3000
private const val EXPAND_LINES = 12
private const val DPI_1X = 160
private const val DPI_2X = 320
private const val DPI_3X = 480
private const val FIELD_DP = 56
private const val WIDTH_DP = 360
private const val BOX_DP = 24
private const val BUTTON_DP = 48
private const val INSET_DP = 4
private const val N = 16
private const val OUTLINE_CELLS = 48
private val RESOLVED =
    listOf(
        "................",
        "................",
        "..##............",
        "...###..........",
        "...#####........",
        "....#..####.....",
        "....##....###...",
        ".....#......###.",
        ".....#......###.",
        "....##....###...",
        "....#..####.....",
        "...#####........",
        "...###..........",
        "..##............",
        "................",
        "................",
    )

/**
 * The chat composer's calm look on the device (I-118; emulator, no glasses, no link): the real composer views drawn
 * off screen in the light and the dark theme at 1x, 2x and 3x, the outline and the Send glyph read from the pixels, the
 * hit areas and positions from the layout. Another field is drawn beside it as the unchanged control.
 */
class AssistantComposerStyleInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext

    private fun context(
        dpi: Int,
        night: Boolean,
    ): Context {
        val config = Configuration(target.resources.configuration)
        config.densityDpi = dpi
        val mode = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
        return target.createConfigurationContext(config)
    }

    private fun onRig(
        dpi: Int,
        night: Boolean,
        block: (AssistantComposerExpandRig) -> Unit,
    ) = instrumentation.runOnMainSync {
        val rig = AssistantComposerExpandRig(context(dpi, night))
        rig.settle()
        block(rig)
    }

    private fun draw(view: View): Bitmap {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap
    }

    private fun send(composer: AssistantComposer): FrameLayout {
        val trailing = checkNotNull(composer.entry.trailing) as ViewGroup
        return trailing.getChildAt(trailing.childCount - 1) as FrameLayout
    }

    @Test
    fun theRestOutlineIsOneDpComposerOutlineInBothThemes() {
        for (night in listOf(false, true)) {
            onRig(DPI_2X, night) { rig ->
                val field = rig.composer.entry
                val style = rig.style
                val shot = draw(field)
                val middle = field.height / 2
                assertEquals("night=$night edge", style.composerOutline, shot.getPixel(1, middle))
                assertEquals("night=$night 1 dp = 2 px, then the fill", style.surface, shot.getPixel(2, middle))
                assertEquals("night=$night height unchanged", FIELD_DP, rig.dp(field.height))
            }
        }
    }

    @Test
    fun theFocusedOutlineIsStillOneDpAndMutedNotTheAccent() {
        for (night in listOf(false, true)) {
            onRig(DPI_2X, night) { rig ->
                val field = rig.composer.entry
                assertTrue("the input takes the focus", field.input.requestFocus())
                val shot = draw(field)
                val middle = field.height / 2
                assertEquals("night=$night edge", rig.style.muted, shot.getPixel(1, middle))
                assertEquals("night=$night never 2 dp", rig.style.surface, shot.getPixel(2, middle))
            }
        }
    }

    @Test
    fun anotherFieldKeepsItsFiftySixDpAndItsTwoDpAccentFocus() {
        for (night in listOf(false, true)) {
            instrumentation.runOnMainSync {
                val ctx = context(DPI_2X, night)
                val style = KitStyle(ctx)
                val plain = KitField(ctx, style, "Label")
                plain.measure(
                    View.MeasureSpec.makeMeasureSpec(style.px(WIDTH_DP), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                plain.layout(0, 0, plain.measuredWidth, plain.measuredHeight)
                assertEquals(style.px(FIELD_DP), plain.measuredHeight)
                val rest = draw(plain)
                assertEquals("night=$night rest", style.outline, rest.getPixel(1, plain.height / 2))
                plain.input.requestFocus()
                val focus = draw(plain)
                assertEquals("night=$night focus", style.accent, focus.getPixel(1, plain.height / 2))
                assertEquals("night=$night focus is 2 dp", style.accent, focus.getPixel(3, plain.height / 2))
            }
        }
    }

    @Test
    fun sendIsTheSetGlyphInWholePixelCellsAtOneTwoAndThreeTimes() {
        val cells = mapOf(DPI_1X to (1 to 4), DPI_2X to (3 to 0), DPI_3X to (4 to 4)) // (cell px, origin px)
        for ((dpi, want) in cells) {
            val (cell, origin) = want
            onRig(dpi, night = true) { rig ->
                val glyph = send(rig.composer).getChildAt(0)
                val shot = draw(glyph)
                assertEquals("24 dp box at $dpi", rig.px(BOX_DP), glyph.width)
                var ink = 0
                for (row in 0 until N) {
                    for (col in 0 until N) {
                        val x = origin + col * cell
                        val y = origin + row * cell
                        val colour = shot.getPixel(x, y)
                        val inked = RESOLVED[row][col] == '#'
                        val expected = if (inked) rig.style.composerIcon else 0
                        assertEquals("cell $col,$row at $dpi", expected, colour)
                        assertEquals("cell $col,$row whole at $dpi", colour, shot.getPixel(x + cell - 1, y + cell - 1))
                        if (inked) ink++
                    }
                }
                assertEquals(OUTLINE_CELLS, ink)
                val name = target.getString(R.string.app_assistant_send)
                assertEquals("the accessible name stays", name, send(rig.composer).contentDescription)
            }
        }
    }

    @Test
    fun theControlsKeepTheirFortyEightDpTargetsAndTheirTwentyFourDpGlyphBoxes() {
        onRig(DPI_2X, night = false) { rig ->
            val sendButton = send(rig.composer)
            assertEquals(BUTTON_DP, rig.dp(sendButton.width))
            assertEquals(BUTTON_DP, rig.dp(sendButton.height))
            assertEquals(BOX_DP, rig.dp(sendButton.getChildAt(0).width))
            val field = rig.composer.entry
            val inset = rig.dp(field.width - (sendButton.left + (sendButton.parent as View).left + sendButton.width))
            assertEquals("Send sits 4 dp from the field's end, as before", INSET_DP, inset)
        }
    }

    @Test
    fun theMicAttachExpandAndSendGlyphsAreAllPaintedComposerIcon() {
        for (night in listOf(false, true)) {
            onRig(DPI_2X, night) { rig ->
                val style = rig.style
                val composer = rig.composer
                val trailing = checkNotNull(composer.entry.trailing) as ViewGroup
                val mic = trailing.getChildAt(0) as ViewGroup
                mic.visibility = View.VISIBLE // idle, no dictation bound: the glyph as it is built
                val attach = composer.attach.button
                attach.measure(exactly(rig.px(BUTTON_DP)), exactly(rig.px(BUTTON_DP)))
                attach.layout(0, 0, attach.measuredWidth, attach.measuredHeight)
                rig.type(EXPAND_LINES)
                rig.settle()
                val expand = checkNotNull(rig.expandButton(target.getString(R.string.app_assistant_expand)))
                val glyphs = mapOf("mic" to mic, "attach" to attach, "expand" to expand, "send" to send(composer))
                for ((name, button) in glyphs) {
                    val inks = inkColours(draw((button as ViewGroup).getChildAt(0)))
                    assertEquals("night=$night $name", setOf(style.composerIcon), inks)
                }
            }
        }
    }

    @Test
    fun thePlacementShotsForTheSheetAreTaggedAndPrinted() {
        for (night in listOf(false, true)) {
            onRig(DPI_2X, night) { rig ->
                val shot = draw(rig.composer.view)
                val bytes = ByteArrayOutputStream().also { shot.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
                val parts = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP).chunked(CHUNK)
                val state = if (night) "dark" else "light"
                parts.forEachIndexed { i, part -> println("$SHOT_TAG: $state ${i + 1}/${parts.size} $part") }
                assertTrue("a composer was drawn", shot.width > 0 && shot.height > 0)
            }
        }
    }

    private fun exactly(px: Int): Int = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)

    /** The distinct colours of every drawn pixel of [shot] (transparent pixels left out). */
    private fun inkColours(shot: Bitmap): Set<Int> {
        val found = HashSet<Int>()
        for (y in 0 until shot.height) {
            for (x in 0 until shot.width) {
                val colour = shot.getPixel(x, y)
                if (colour != 0) found.add(colour)
            }
        }
        return found
    }
}
