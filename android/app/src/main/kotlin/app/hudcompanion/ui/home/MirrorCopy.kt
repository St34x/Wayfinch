// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.R
import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.page.ImageBox
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageLayout
import app.hudcompanion.glasses.page.TextBox
import app.hudcompanion.state.GlassesMirror
import app.hudcompanion.state.MirrorAiPhase

/**
 * What the Home mirror copies (GS-4, operator 2026-11-15: the phone cannot read the firmware's screen back, so it
 * draws its OWN copy of the glasses screen from [GlassesMirror]); every element copies one of the operator's design
 * reference screenshots (R07 ... R15), elements with no reference are not drawn. Render rules, first match wins:
 * 1. [OUR_PAGE]: a page of ours is on the lens ([GlassesMirror.ourPage]): that page exactly, as sent.
 * 2. [AI_WINDOW]: the Even AI session is LISTENING: the dashboard copy under the "Even AI Listening" band of R15
 *    (the content under the band blanked). THINKING, ANSWERING, HOLDING and the words we sent have no reference
 *    screenshot: they are not drawn (the dashboard copy shows) until the operator picks a look.
 * 3. [DASHBOARD]: else the copy of the native dashboard ([CopyLayout], R07, R08, R11, R45): left the vendor
 *    Watchface layout of R45 ([CopyCorners]: the phone's date, the glasses battery `G` with five bars, the cloud with
 *    the temperature, the bell with the unread count; a value with no source is `--`) and the big two-row clock;
 *    right one outlined card with the widget texts WE sent ([GlassesMirror.widgets]); an empty list draws no card,
 *    never invented vendor content (no page dots, no news card).
 */
internal enum class MirrorSurface { OUR_PAGE, AI_WINDOW, DASHBOARD }

/** The render rule of [MirrorSurface] for [mirror]. */
internal fun mirrorSurface(mirror: GlassesMirror): MirrorSurface =
    when {
        mirror.ourPage != null -> MirrorSurface.OUR_PAGE
        mirror.ai.phase == MirrorAiPhase.LISTENING -> MirrorSurface.AI_WINDOW
        else -> MirrorSurface.DASHBOARD
    }

/**
 * The colour rule (operator: green when the glasses display is active, grey when it is off): green only when
 * [GlassesMirror.displayActive] is true; false (off) AND null (UNKNOWN: no source proves the display on) are grey.
 */
internal fun mirrorGreen(mirror: GlassesMirror): Boolean = mirror.displayActive == true

/**
 * What the Home mirror card paints: the [picture] of the copy ([mirrorCopy]), whether it is [green], and the image
 * boxes it paints in the dim ink instead of the live one ([dim]: the battery's unlit bars, R45 light grey).
 */
internal data class MirrorScreen(
    val picture: GlassesPicture,
    val green: Boolean,
    val dim: Set<String> = emptySet(),
)

/**
 * The copy of [mirror] at [clock] with the left part's [status] and its colour rule; [text] as in [mirrorCopy]. The
 * one swap point (operator R18, 2026-11-15): Home calls only this function, so another drawing or another green /
 * grey source replaces it here. A page of ours is drawn as sent: nothing of it is dimmed.
 */
internal fun mirrorScreen(
    mirror: GlassesMirror,
    clock: MirrorClock,
    status: MirrorStatus,
    text: (Int) -> String,
): MirrorScreen {
    val dim = if (mirrorSurface(mirror) == MirrorSurface.OUR_PAGE) emptySet() else setOf(CopyCorners.UNLIT)
    return MirrorScreen(mirrorCopy(mirror, clock, status, text), mirrorGreen(mirror), dim)
}

/** The phone's clock for the copy: the [date] line and the two clock rows ([hours], [minutes], two digits each). */
internal data class MirrorClock(
    val date: String,
    val hours: String,
    val minutes: String,
)

/**
 * The live values of the left part's corners (R45; the reference's values are examples): the glasses [battery] level
 * 0..100 from the link, the [unread] count and the weather corner [temperature] (WEATHER-PHONE: its glyph and its
 * text, `27c`); null = no value (drawn as `--`).
 */
internal data class MirrorStatus(
    val battery: Int?,
    val unread: Int?,
    val temperature: WeatherCell?,
)

/**
 * The picture the mirror draws for [mirror] at [clock] with [status] (rules of [MirrorSurface]); [text] resolves a
 * string resource (the Android side passes `getString`). Lens pixels, 576 x 288.
 */
internal fun mirrorCopy(
    mirror: GlassesMirror,
    clock: MirrorClock,
    status: MirrorStatus,
    text: (Int) -> String,
): GlassesPicture =
    when (mirrorSurface(mirror)) {
        MirrorSurface.OUR_PAGE -> {
            mirror.ourPage ?: GlassesPicture.empty()
        }

        MirrorSurface.AI_WINDOW -> {
            dashboard(mirror, clock, status, text).under(text(R.string.app_home_copy_ai_listening)).picture()
        }

        MirrorSurface.DASHBOARD -> {
            dashboard(mirror, clock, status, text).picture()
        }
    }

/** The boxes of one copy and their content, in drawing order. */
private data class Parts(
    val texts: Map<TextBox, String>,
    val images: Map<ImageBox, PageImage>,
) {
    fun picture(): GlassesPicture =
        GlassesPicture(
            PageLayout(texts.keys.toList(), images.keys.toList()),
            texts.mapKeys { it.key.id },
            images.mapKeys { it.key.id },
        )

    /**
     * These parts under the R15 band titled [title]: every tile blanked inside the band, a text box that reaches into
     * it cut above it (or dropped), then the band outline, the centred title and the waveform glyph.
     */
    fun under(title: String): Parts {
        val band = CopyLayout.BAND.rect
        val cut =
            texts.mapNotNull { (box, value) ->
                when {
                    !CopyDrawing.overlaps(box.rect, band) -> box to value
                    box.rect.y < band.y -> box.copy(rect = box.rect.copy(height = band.y - box.rect.y)) to value
                    else -> null
                }
            }
        val blanked = images.mapValues { (box, tile) -> CopyDrawing.blanked(tile, box.rect, band) }
        val bandImages = mapOf(CopyLayout.BAND to CopyLayout.bandTile(), CopyLayout.WAVE to CopyLayout.waveTile())
        return Parts(cut.toMap() + (CopyLayout.title(title) to title), blanked + bandImages)
    }
}

private fun dashboard(
    mirror: GlassesMirror,
    clock: MirrorClock,
    status: MirrorStatus,
    text: (Int) -> String,
): Parts {
    val widgets = mirror.widgets.isNotEmpty()
    val texts = linkedMapOf<TextBox, String>()
    if (widgets) texts[CopyLayout.WIDGETS] = mirror.widgets.joinToString("\n")
    val images = linkedMapOf<ImageBox, PageImage>()
    if (widgets) images[CopyLayout.CARD] = CopyLayout.cardTile()
    images.putAll(CopyCorners.left(clock.date, status, text))
    images[CopyLayout.HOURS] = DotDigits.pair(clock.hours)
    images[CopyLayout.MINUTES] = DotDigits.pair(clock.minutes)
    return Parts(texts, images)
}
