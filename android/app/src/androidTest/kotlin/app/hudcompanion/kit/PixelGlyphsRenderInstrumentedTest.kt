// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.shell.kit.KitStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Break attempts on the pixel icon set (T1.422): every glyph of the kit's `Glyph` enum, in both forms, in both layout
 * directions, in the light and the dark tint, at six screen densities and at three view sizes (its own box, 8 dp more,
 * 48 dp), is drawn onto a bitmap and compared pixel for pixel with the oracle of spec 10 section 2: cell = floor(box
 * px / n) whole pixels, the grid centred, an inked cell exactly the tint (no anti-aliasing), every other pixel
 * transparent. A blank glyph, a smeared edge, a shifted grid or a form that does not follow the layout direction fails.
 * The view class is internal to the shell module, so it is reached by reflection.
 */
class PixelGlyphsRenderInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val viewClass = Class.forName("app.hudcompanion.shell.kit.GlyphView")
    private val glyphClass = Class.forName("app.hudcompanion.shell.kit.KitGlyph")
    private val shapeClass = Class.forName("app.hudcompanion.shell.kit.GlyphShape")
    private val glyphs: List<Any> = checkNotNull(glyphClass.enumConstants).map { it as Any }

    private fun name(glyph: Any): String = (glyph as Enum<*>).name

    private fun shape(glyph: Any): Any = glyphClass.getMethod("getShape").invoke(glyph) as Any

    private fun shapeFor(
        glyph: Any,
        rtl: Boolean,
    ): Any = glyphClass.getMethod("shapeFor", Boolean::class.javaPrimitiveType).invoke(glyph, rtl) as Any

    private fun boxDp(shape: Any): Int = shapeClass.getMethod("getBoxDp").invoke(shape) as Int

    @Suppress("UNCHECKED_CAST") // reason: the reflected GlyphShape.rows returns List<String>
    private fun rows(
        shape: Any,
        filled: Boolean,
    ): List<String> {
        val method = shapeClass.getMethod("rows", Boolean::class.javaPrimitiveType)
        return method.invoke(shape, filled) as List<String>
    }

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

    /** One draw: [screen] is (dpi, night), [form] is (filled, rtl). */
    private class Variant(
        val screen: Pair<Int, Boolean>,
        val glyph: Any,
        val sizeDp: Int,
        val form: Pair<Boolean, Boolean>,
    ) {
        val dpi: Int get() = screen.first
        val night: Boolean get() = screen.second
        val filled: Boolean get() = form.first
        val rtl: Boolean get() = form.second
    }

    private val contexts: Map<Pair<Int, Boolean>, Context> by lazy {
        DENSITIES.flatMap { dpi -> listOf(false, true).map { night -> (dpi to night) to context(dpi, night) } }.toMap()
    }

    private fun variantsOf(
        screen: Pair<Int, Boolean>,
        glyph: Any,
    ): List<Variant> {
        val box = boxDp(shape(glyph))
        val forms = listOf(false, true).flatMap { filled -> listOf(false, true).map { rtl -> filled to rtl } }
        return listOf(box, box + 8, BIG_DP).flatMap { sizeDp -> forms.map { Variant(screen, glyph, sizeDp, it) } }
    }

    private fun variants(): List<Variant> =
        contexts.keys.flatMap { screen -> glyphs.flatMap { variantsOf(screen, it) } }

    /** The pixels (row-major, ARGB) of the variant's glyph view, drawn by the kit's own `onDraw`. */
    private fun draw(variant: Variant): Pair<Int, IntArray> {
        val context = checkNotNull(contexts[variant.dpi to variant.night])
        val style = KitStyle(context)
        val int = Int::class.javaPrimitiveType
        val ctor = viewClass.getDeclaredConstructor(Context::class.java, KitStyle::class.java, glyphClass, int, int)
        var out: Pair<Int, IntArray>? = null
        instrumentation.runOnMainSync {
            val view = ctor.newInstance(context, style, variant.glyph, style.iconTint, variant.sizeDp) as View
            viewClass.getMethod("setFilled", Boolean::class.javaPrimitiveType).invoke(view, variant.filled)
            view.layoutDirection = if (variant.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            view.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            check(view.measuredWidth == view.measuredHeight) { "${name(variant.glyph)}: not square" }
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val side = view.measuredWidth
            val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            out = side to IntArray(side * side).also { bitmap.getPixels(it, 0, side, 0, 0, side, side) }
        }
        return checkNotNull(out)
    }

    /** The pixels the oracle wants: the tint on an inked cell of the grid of [rows], 0 everywhere else. */
    private fun expected(
        rows: List<String>,
        side: Int,
        tint: Int,
    ): IntArray {
        val n = rows.size
        val cell = maxOf(1, side / n)
        val origin = (side - cell * n) / 2
        return IntArray(side * side) { i ->
            val gx = i % side - origin
            val gy = i / side - origin
            val inGrid = gx in 0 until cell * n && gy in 0 until cell * n
            if (inGrid && rows[gy / cell][gx / cell] == '#') tint else 0
        }
    }

    /** The ways [variant] differs from the oracle: pixels that are not exactly the oracle's, or no ink at all. */
    private fun misses(variant: Variant): List<String> {
        val (side, pixels) = draw(variant)
        val tint = KitStyle(checkNotNull(contexts[variant.dpi to variant.night])).iconTint
        val want = expected(rows(shapeFor(variant.glyph, variant.rtl), variant.filled), side, tint)
        val bad = pixels.indices.count { pixels[it] != want[it] }
        val key = "${name(variant.glyph)} dpi ${variant.dpi} night ${variant.night} ${variant.sizeDp}dp"
        val said = "$key on=${variant.filled} rtl=${variant.rtl}"
        return listOfNotNull(
            "$said: $bad of ${pixels.size} pixels differ".takeIf { bad > 0 },
            "$said: BLANK".takeIf { pixels.all { it == 0 } },
        )
    }

    @Test
    fun everyGlyphIsDrawnCellForCellInAnyFormDirectionTintDensityAndSize() {
        val all = variants()
        val misses = all.flatMap { misses(it) }
        assertTrue("only ${all.size} draws", all.size >= glyphs.size * MIN_VARIANTS)
        assertEquals("misses (${misses.size} of ${all.size}): ${misses.take(LISTED)}", emptyList<String>(), misses)
    }

    @Test
    fun onlyTheBackArrowAndTheChevronMirrorAndTheirMirrorIsTheColumnsReversed() {
        val directional = glyphs.filter { shapeFor(it, true) !== shape(it) }.map { name(it) }.toSet()
        assertEquals(setOf("BACK", "CHEVRON"), directional)
        for (glyph in glyphs) {
            for (filled in listOf(false, true)) {
                val ltr = rows(shapeFor(glyph, false), filled)
                val rtl = rows(shapeFor(glyph, true), filled)
                if (name(glyph) in directional) {
                    val flipped = ltr.map { it.reversed() }
                    assertNotEquals("${name(glyph)} is symmetric: a mirror test would pass vacuously", ltr, flipped)
                    assertEquals("${name(glyph)} on=$filled", flipped, rtl)
                } else {
                    assertEquals("${name(glyph)} on=$filled", ltr, rtl)
                }
            }
        }
    }

    @Test
    fun theTabGlyphsChangeShapeWhenSelectedAndEveryGlyphHasInkInBothForms() {
        for (glyph in glyphs) {
            for (filled in listOf(false, true)) {
                assertTrue("${name(glyph)} on=$filled is blank", rows(shape(glyph), filled).any { '#' in it })
            }
        }
        for (tab in listOf("HOME", "BIRD", "PLUGINS", "SETTINGS")) {
            val glyph = glyphs.first { name(it) == tab }
            assertNotEquals("$tab: selected looks like unselected", rows(shape(glyph), false), rows(shape(glyph), true))
        }
    }

    @Test
    fun theLightAndTheDarkTintDiffer() {
        assertNotEquals(KitStyle(context(DPI_2X, false)).iconTint, KitStyle(context(DPI_2X, true)).iconTint)
    }

    private companion object {
        val DENSITIES = listOf(160, 240, 320, 420, 480, 640)
        const val DPI_2X = 320
        const val BIG_DP = 48
        const val MIN_VARIANTS = 100
        const val LISTED = 12
    }
}
