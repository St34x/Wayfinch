// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageRect
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.MirrorZone
import app.hudcompanion.uitokens.generated.Hud
import app.hudcompanion.uitokens.generated.Size
import kotlin.math.roundToInt
import app.hudcompanion.uitokens.generated.Color as TokenColour

/**
 * The glasses screen drawn by the phone (T1.418, `10-phone-screens.md` section 7.2 preview, UX-APP-126): the
 * [GlassesPicture] at 576:288, image tiles from [PageImage.isLit] pixel for pixel (nearest lens pixel), text boxes in
 * the app font, top-left in the box and clipped to it (not glyph-identical to the lens; tiles are). No card
 * (T1.263b): the glasses' black is the Home mirror zone ([MirrorZone.fill], one step darker than the page), no
 * rounded clip. Display on: the theme's live ink ([PreviewColours]) with its alpha multiplied by the brightness gain,
 * never under 3:1 on the zone; display off: the same picture in [MirrorZone.offInk]. Only the picture: the
 * screen-reader name belongs to the Home mirror (T1.383a), so this view is hidden from accessibility.
 */
internal class GlassesPictureView(
    context: Context,
    private val style: KitStyle,
) : View(context) {
    private var picture: GlassesPicture = GlassesPicture.empty()
    private var gain: Float = 1f
    private var displayOn: Boolean = true
    private val frame = PreviewFrame()
    private val frameCanvas = Canvas()
    private var bitmap: Bitmap? = null
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /**
     * Draws [picture] at [gain] (0..1, see [PreviewPixels.gainFor]), green while [displayOn], grey otherwise; the
     * image boxes named in [dim] in the dim ink ([PreviewInk.dim]).
     */
    fun show(
        picture: GlassesPicture,
        gain: Float,
        displayOn: Boolean,
        dim: Set<String> = emptySet(),
    ) {
        this.picture = picture
        frame.dim = dim
        this.gain = gain
        this.displayOn = displayOn
        render()
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, width * Hud.Canvas.H_PX / Hud.Canvas.W_PX)
    }

    override fun onSizeChanged(
        w: Int,
        h: Int,
        oldw: Int,
        oldh: Int,
    ) = render()

    /** Only blits: the picture is painted into [bitmap] by [render] after [show] or a size change, never here. */
    override fun onDraw(canvas: Canvas) {
        bitmap?.let { canvas.drawBitmap(it, 0f, 0f, null) }
    }

    /** Paints the picture into the reused bitmap and pixel buffer (a new one only for a new size), then invalidates. */
    private fun render() {
        if (width <= 0 || height <= 0) return
        val ink = PreviewInk.of(PreviewColours.of(style.night), gain, displayOn)
        val target =
            bitmap?.takeIf { it.width == width && it.height == height }
                ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                    bitmap = it
                    frameCanvas.setBitmap(it)
                }
        target.setPixels(frame.fill(picture, width, height, ink), 0, width, 0, 0, width, height)
        textPaint.color = ink.lit
        textPaint.textSize = PreviewPixels.textSizePx(height)
        PreviewPixels.textLines(picture, width, height) { textPaint.measureText(it) }.forEach { line ->
            frameCanvas.save()
            frameCanvas.clipRect(line.clip.left, line.clip.top, line.clip.right, line.clip.bottom)
            frameCanvas.drawText(line.text, line.x, line.top - textPaint.ascent(), textPaint)
            frameCanvas.restore()
        }
        invalidate()
    }
}

/**
 * The three token colours of the preview: [page] for the glasses' black (the Home mirror zone, T1.263b round 2),
 * [ink] for their light while the display is on, [off] for the same lit pixels while it is off.
 */
internal data class PreviewColours(
    val page: Int,
    val ink: Int,
    val off: Int,
) {
    companion object {
        /**
         * The [night] theme's zone ([MirrorZone.fill]), live ink and off ink ([MirrorZone.offInk]). The live ink is
         * the HUD green in the dark theme (12.3:1 on the dark zone) and the HUD's dark green `Hud.DIM` in the light
         * theme (3.9:1 on the light zone; the HUD green there is 1.1:1).
         */
        fun of(night: Boolean): PreviewColours {
            val ink = if (night) TokenColour.Hud.FG else TokenColour.Hud.DIM
            return PreviewColours(MirrorZone.fill(night), ink.toInt(), MirrorZone.offInk(night))
        }
    }
}

/**
 * The two colours of one draw: [unlit] for the glasses' black, [lit] for their ink; both opaque ARGB. [dim] is the ink
 * of secondary content of the phone's copy (the battery's unlit bars, R45 light grey): the HUD's dim share of its ink
 * (`color.hud.dim` of `color.hud.fg`, one half) of [lit] over [unlit], so it follows the theme, the brightness and the
 * off ink.
 */
internal data class PreviewInk(
    val unlit: Int,
    val lit: Int,
) {
    val dim: Int get() = over(lit, unlit, dimShare())

    companion object {
        /**
         * [PreviewColours.page] for the unlit pixels; display on: [PreviewColours.ink] with its alpha times [gain] over
         * the page (the page is never scaled), raised in 1/255 steps until it reads [PreviewContrast.MIN] on the page
         * (T1.263b: a low brightness level never makes the mirror unreadable); display off: [PreviewColours.off] made
         * opaque, at any gain.
         */
        fun of(
            colours: PreviewColours,
            gain: Float,
            displayOn: Boolean,
        ): PreviewInk {
            val unlit = colours.page or OPAQUE
            if (!displayOn) return PreviewInk(unlit, colours.off or OPAQUE)
            val ink = colours.ink
            val full = channel(ink, ALPHA_SHIFT) / MAX_CHANNEL
            var alpha = full * gain.coerceIn(0f, 1f)
            var blended = over(ink, unlit, alpha)
            while (alpha < full && PreviewContrast.ratio(blended, unlit) < PreviewContrast.MIN) {
                alpha = (alpha + 1f / MAX_CHANNEL).coerceAtMost(full)
                blended = over(ink, unlit, alpha)
            }
            return PreviewInk(unlit, blended)
        }

        /** [ink] at [alpha] over the opaque [unlit], opaque. */
        private fun over(
            ink: Int,
            unlit: Int,
            alpha: Float,
        ): Int = channels { shift -> mix(ink, unlit, shift, alpha) }

        /** The HUD's dim ink as a share of its live ink: the brightest channel of `color.hud.dim` over that of `fg`. */
        private fun dimShare(): Float =
            RGB_SHIFTS.maxOf { channel(TokenColour.Hud.DIM.toInt(), it) } /
                RGB_SHIFTS.maxOf { channel(TokenColour.Hud.FG.toInt(), it) }

        /** An opaque colour whose red, green and blue channels are [value] of the channel's shift. */
        private fun channels(value: (Int) -> Int): Int =
            RGB_SHIFTS.fold(OPAQUE) { colour, shift -> colour or (value(shift) shl shift) }

        private fun channel(
            colour: Int,
            shift: Int,
        ): Float = ((colour ushr shift) and CHANNEL_MASK).toFloat()

        private fun mix(
            top: Int,
            bottom: Int,
            shift: Int,
            alpha: Float,
        ): Int = (channel(top, shift) * alpha + channel(bottom, shift) * (1f - alpha)).roundToInt()

        private const val OPAQUE = -0x1000000
        private const val ALPHA_SHIFT = 24
        private const val CHANNEL_MASK = 0xFF
        private const val MAX_CHANNEL = 255f
        private val RGB_SHIFTS = listOf(16, 8, 0)
    }
}

/** A rectangle in view pixels, right and bottom exclusive. */
internal data class PreviewRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

/** One text line of a text box: drawn at [x] with its top at [top], clipped to [clip] (the box in view pixels). */
internal data class PreviewLine(
    val text: String,
    val x: Float,
    val top: Float,
    val clip: PreviewRect,
)

/**
 * The Android-free pixel buffer of [GlassesPictureView]: one array, kept while the pixel count stays, refilled by
 * [fill] on every gain or picture change, so a brightness drag allocates nothing (T1.418 review I-3).
 */
internal class PreviewFrame {
    private var argb = IntArray(0)
    private var width = 0
    private var height = 0

    /** The image boxes [fill] paints in [PreviewInk.dim] (none by default: every tile in the live ink). */
    var dim: Set<String> = emptySet()

    /**
     * Row-major ARGB pixels of [picture] at [width] x [height]: [PreviewInk.unlit] except the lit tile pixels, which
     * take [PreviewInk.lit], or [PreviewInk.dim] in the image boxes named in [dim].
     */
    fun fill(
        picture: GlassesPicture,
        width: Int,
        height: Int,
        ink: PreviewInk,
    ): IntArray {
        if (argb.size != width * height) argb = IntArray(width * height)
        this.width = width
        this.height = height
        argb.fill(ink.unlit)
        picture.layout.images.forEach { box ->
            picture.images[box.id]?.let { paint(box.rect, it, if (box.id in dim) ink.dim else ink.lit) }
        }
        return argb
    }

    /** Sets [lit] on every view pixel whose nearest lens pixel is a lit pixel of [tile] at [rect]. */
    private fun paint(
        rect: PageRect,
        tile: PageImage,
        lit: Int,
    ) {
        val xs = span(rect.x, rect.width, width, Hud.Canvas.W_PX)
        for (py in span(rect.y, rect.height, height, Hud.Canvas.H_PX)) {
            val ty = py * Hud.Canvas.H_PX / height - rect.y
            for (px in xs) {
                if (tile.isLit(px * Hud.Canvas.W_PX / width - rect.x, ty)) argb[py * width + px] = lit
            }
        }
    }

    /** The view pixels whose nearest lens pixel lies in [start, start + length) of a [lens]-wide axis. */
    private fun span(
        start: Int,
        length: Int,
        view: Int,
        lens: Int,
    ): IntRange = ceilDiv(start * view, lens) until ceilDiv((start + length) * view, lens).coerceAtMost(view)

    private fun ceilDiv(
        a: Int,
        b: Int,
    ): Int = (a + b - 1) / b
}

/** The Android-free text half of [GlassesPictureView]: the gain and the text lines of a picture at a view size. */
internal object PreviewPixels {
    /** The mirror gain of a brightness level (spec 10 section 7.2): 0.2 + 0.8 x level / 100, level clamped 0..100. */
    fun gainFor(level: Int): Float = GAIN_FLOOR + GAIN_SPAN * level.coerceIn(0, LEVEL_MAX) / LEVEL_MAX

    /** The text size in view pixels: a share of the lens line pitch at this height. */
    fun textSizePx(height: Int): Float = Hud.Text.LINE_PITCH_PX * scale(height) * TEXT_OF_PITCH

    /**
     * The lines of every written text box, wrapped to the box width by [measure] (words, a too-long word by code
     * points); only lines that fit the box height whole are kept, so no line starts or ends outside its box, and at
     * most the lens's [Hud.Text.LINES] per box.
     */
    fun textLines(
        picture: GlassesPicture,
        width: Int,
        height: Int,
        measure: (String) -> Float,
    ): List<PreviewLine> =
        picture.layout.texts.flatMap { box ->
            val text = picture.texts[box.id] ?: return@flatMap emptyList()
            val clip = clipOf(box.rect, width, height)
            val pad = Size.Hud.TEXT_BOX_PAD_PX * scale(height)
            val pitch = Hud.Text.LINE_PITCH_PX * scale(height)
            val fit = ((clip.bottom - clip.top - 2 * pad) / pitch).toInt().coerceIn(0, Hud.Text.LINES)
            TextWrap.wrap(text, clip.right - clip.left - 2 * pad, measure).take(fit).mapIndexed { i, line ->
                PreviewLine(line, clip.left + pad, clip.top + pad + i * pitch, clip)
            }
        }

    private fun scale(height: Int): Float = height.toFloat() / Hud.Canvas.H_PX

    private fun clipOf(
        rect: PageRect,
        width: Int,
        height: Int,
    ): PreviewRect =
        PreviewRect(
            rect.x * width / Hud.Canvas.W_PX,
            rect.y * height / Hud.Canvas.H_PX,
            (rect.x + rect.width) * width / Hud.Canvas.W_PX,
            (rect.y + rect.height) * height / Hud.Canvas.H_PX,
        )

    private const val GAIN_FLOOR = 0.2f
    private const val GAIN_SPAN = 0.8f
    private const val LEVEL_MAX = 100
    private const val TEXT_OF_PITCH = 0.75f
}

/** Greedy word wrap to a pixel width; a word wider than the width is cut by code points. */
internal object TextWrap {
    fun wrap(
        text: String,
        maxWidth: Float,
        measure: (String) -> Float,
    ): List<String> = text.split('\n').flatMap { paragraph(it, maxWidth, measure) }

    private fun paragraph(
        text: String,
        maxWidth: Float,
        measure: (String) -> Float,
    ): List<String> {
        val lines = mutableListOf<String>()
        var line = ""
        text.split(' ').forEach { word ->
            val joined = if (line.isEmpty()) word else "$line $word"
            if (measure(joined) <= maxWidth) {
                line = joined
            } else {
                if (line.isNotEmpty()) lines += line
                line = cut(word, maxWidth, measure, lines)
            }
        }
        return lines + line
    }

    /** Adds the full-width pieces of [word] to [into] and returns the rest. */
    private fun cut(
        word: String,
        maxWidth: Float,
        measure: (String) -> Float,
        into: MutableList<String>,
    ): String {
        var rest = word
        while (rest.isNotEmpty() && measure(rest) > maxWidth) {
            var end = Character.charCount(rest.codePointAt(0)) // at least one code point; the clip cuts a wider one
            while (end < rest.length) {
                val next = end + Character.charCount(rest.codePointAt(end))
                if (measure(rest.substring(0, next)) > maxWidth) break
                end = next
            }
            into += rest.substring(0, end)
            rest = rest.substring(end)
        }
        return rest
    }
}
