// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.R
import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageLayout
import app.hudcompanion.glasses.page.PageRect
import app.hudcompanion.glasses.page.TextBox
import app.hudcompanion.hud.text.textWidth
import app.hudcompanion.state.AiMirror
import app.hudcompanion.state.GlassesMirror
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.MirrorAiPhase
import app.hudcompanion.state.ScreenOwner
import app.hudcompanion.uitokens.generated.Hud
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Stroke
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * GS-4, the phone's own copy of the glasses screen ([mirrorCopy], [mirrorGreen]), each element after its reference
 * screenshot (R17): one test per render rule (our page exactly; the R15 Even AI Listening band over the dashboard;
 * the dashboard copy of R07 / R08 / R45 with the phone's clock, the R45 corners and the widget card), one per colour
 * rule (green only for an active display; off and UNKNOWN grey), elements with no reference not drawn, and planted
 * negatives the same oracles must reject (UNKNOWN painted green, an invented right-side text, the AI band over our
 * page).
 */
class MirrorCopyTest {
    private val clock = MirrorClock("Sun 15", "09", "53")
    private val status = MirrorStatus(battery = 85, unread = null, temperature = null)
    private val up = GlassesMirror(link = GlassesState.G5_CONNECTED)
    private val ours = GlassesPicture.textWall("our page text")
    private val widget = up.copy(battery = 85, charging = false, widgets = listOf("Wayfinch widget OK"))

    /** A fake `getString`: the copy's own resources as in `strings_home.xml`, any other id as `s<id>`. */
    private val text: (Int) -> String = { id ->
        when (id) {
            R.string.app_home_copy_none -> "--"
            R.string.app_home_copy_battery_label -> "G"
            R.string.app_home_copy_temperature -> "%1\$dc"
            else -> "s$id"
        }
    }

    private fun copy(mirror: GlassesMirror) = mirrorCopy(mirror, clock, status, text)

    /** The texts of every box that starts in the right part of the canvas (the widget side of the dashboard). */
    private fun rightSide(picture: GlassesPicture): List<String> =
        picture.layout.texts
            .filter { it.rect.x >= CopyLayout.LEFT_W }
            .mapNotNull { picture.texts[it.id] }

    private fun lit(tile: PageImage): List<Boolean> =
        (0 until tile.height).flatMap { y -> (0 until tile.width).map { x -> tile.isLit(x, y) } }

    /** Every lit pixel of the picture's tiles in canvas coordinates, per box id. */
    private fun litPixels(picture: GlassesPicture): Map<String, List<Pair<Int, Int>>> =
        picture.layout.images.associate { box ->
            val tile = picture.images.getValue(box.id)
            box.id to
                (0 until tile.height).flatMap { y ->
                    (0 until tile.width).filter { x -> tile.isLit(x, y) }.map { x -> box.rect.x + x to box.rect.y + y }
                }
        }

    private fun inRect(
        rect: PageRect,
        at: Pair<Int, Int>,
    ) = at.first in rect.x until rect.x + rect.width && at.second in rect.y until rect.y + rect.height

    @Test
    fun `rule 1 - a page of ours on the lens is drawn exactly, even while Even AI listens`() {
        listOf(MirrorAiPhase.IDLE, MirrorAiPhase.LISTENING, MirrorAiPhase.THINKING).forEach { phase ->
            val mirror = up.copy(screen = ScreenOwner.OURS, ourPage = ours, ai = AiMirror(phase))
            assertEquals(MirrorSurface.OUR_PAGE, mirrorSurface(mirror), "$phase")
            assertSame(ours, copy(mirror), "$phase: the very page sent")
        }
    }

    @Test
    fun `rule 2 - listening draws the R15 band with its title centred and the waveform over the blanked dashboard`() {
        val mirror = widget.copy(ai = AiMirror(MirrorAiPhase.LISTENING, asked = "what time is it"))
        assertEquals(MirrorSurface.AI_WINDOW, mirrorSurface(mirror))
        val picture = copy(mirror)
        val title = text(R.string.app_home_copy_ai_listening)
        val box = picture.layout.texts.single { picture.texts[it.id] == title }
        val band = CopyLayout.BAND.rect
        val centre = box.rect.x + (textWidth(title) + 2 * Size.Hud.TEXT_BOX_PAD_PX) / 2
        assertTrue(abs(centre - (band.x + band.width / 2)) <= 1, "the title is centred on the band")
        assertTrue(CopyLayout.WAVE.id in picture.images && CopyLayout.BAND.id in picture.images, "band and waveform")
        val under = litPixels(picture).filterKeys { it !in setOf(CopyLayout.BAND.id, CopyLayout.WAVE.id) }
        under.forEach { (id, at) -> assertTrue(at.none { inRect(band, it) }, "$id shows through the band") }
        val others = picture.layout.texts.filter { it != box }
        others.forEach { assertFalse(CopyDrawing.overlaps(it.rect, band), "${it.id} runs into the band") }
        assertFalse(picture.texts.values.any { "what time" in it }, "the words we sent have no reference: not drawn")
    }

    @Test
    fun `rule 2 - the other Even AI phases have no reference and draw the dashboard copy`() {
        listOf(MirrorAiPhase.THINKING, MirrorAiPhase.ANSWERING, MirrorAiPhase.HOLDING).forEach { phase ->
            val mirror = widget.copy(ai = AiMirror(phase, asked = "q", answer = "a"))
            assertEquals(MirrorSurface.DASHBOARD, mirrorSurface(mirror), "$phase")
            assertEquals(lit(copy(widget)), lit(copy(mirror)), "$phase: no band, no AI text")
        }
    }

    @Test
    fun `rule 3 - the dashboard copy - the R45 corners and the two-row clock left, the widget card right`() {
        assertEquals(MirrorSurface.DASHBOARD, mirrorSurface(widget))
        val picture = copy(widget)
        assertEquals(listOf("Wayfinch widget OK"), rightSide(picture), "the widget text we sent")
        val corners = listOf("date", "battery", CopyCorners.UNLIT, "weather", "unread")
        val ids = listOf(CopyLayout.CARD.id) + corners + listOf(CopyLayout.HOURS, CopyLayout.MINUTES).map { it.id }
        assertEquals(ids, picture.layout.images.map { it.id })
        val icon = CopyCorners.batteryTile(85, "G", "--")
        assertEquals(lit(icon), lit(picture.images.getValue("battery")), "the R45 battery at 85 %")
        assertEquals(lit(DotDigits.pair("09")), lit(picture.images.getValue(CopyLayout.HOURS.id)), "09 on top")
        assertEquals(lit(DotDigits.pair("53")), lit(picture.images.getValue(CopyLayout.MINUTES.id)), "53 below")
        val left =
            picture.layout.images
                .filter { it.id in corners }
                .map { it.rect } + CopyLayout.HOURS.rect
        (left + CopyLayout.MINUTES.rect).forEach { rect ->
            assertTrue(rect.x + rect.width <= CopyLayout.LEFT_W, "$rect: in the left part")
        }
        assertTrue(CopyLayout.HOURS.rect.y + CopyLayout.HOURS.rect.height <= CopyLayout.MINUTES.rect.y, "hours above")
        val card = CopyLayout.CARD.rect
        val body = CopyLayout.WIDGETS.rect
        assertTrue(body.x > card.x && body.x + body.width < card.x + card.width, "the text sits inside the card")
    }

    @Test
    fun `rule 3 - no widget sent draws no card and nothing on the right, never invented vendor content`() {
        val picture = copy(up.copy(battery = 85))
        assertEquals(emptyList<String>(), rightSide(picture))
        assertFalse(CopyLayout.CARD.id in picture.images, "no empty card")
        assertEquals(emptySet<String>(), picture.texts.keys, "no page dots or news card, the left part is tiles")
        assertTrue(picture.layout.images.all { it.rect.x + it.rect.width <= CopyLayout.LEFT_W }, "nothing right")
    }

    @Test
    fun `rule 3 - the battery comes from the live status, charging has no reference and changes nothing`() {
        val unknown = mirrorCopy(widget, clock, status.copy(battery = null), text)
        assertEquals(lit(CopyCorners.batteryTile(null, "G", "--")), lit(unknown.images.getValue("battery")))
        assertEquals(lit(copy(widget)), lit(copy(widget.copy(charging = true))), "charging: nothing drawn")
    }

    @Test
    fun `the card outline is a thin rounded ring on the tokens`() {
        val ring = CopyLayout.cardTile()
        val stroke = Stroke.Hud.FRAME_PX
        assertFalse(ring.isLit(0, 0), "a rounded corner leaves the corner pixel unlit")
        assertTrue(ring.isLit(ring.width / 2, 0) && ring.isLit(ring.width / 2, stroke - 1), "the top edge")
        assertFalse(ring.isLit(ring.width / 2, stroke), "the ring is stroke.hud.frame thick")
        assertFalse(ring.isLit(ring.width / 2, ring.height / 2), "hollow inside")
    }

    @Test
    fun `no lit pixel or box touches the canvas rim - the mirror keeps no frame`() {
        listOf(widget, widget.copy(ai = AiMirror(MirrorAiPhase.LISTENING))).forEach { mirror ->
            val picture = copy(mirror)
            val rim =
                litPixels(picture).values.flatten().filter { (x, y) ->
                    x == 0 || y == 0 || x == Hud.Canvas.W_PX - 1 || y == Hud.Canvas.H_PX - 1
                }
            assertEquals(emptyList<Pair<Int, Int>>(), rim)
            (picture.layout.texts.map { it.rect } + picture.layout.images.map { it.rect }).forEach { rect ->
                assertTrue(rect.x > 0 && rect.y > 0, "$rect")
                assertTrue(rect.x + rect.width < Hud.Canvas.W_PX && rect.y + rect.height < Hud.Canvas.H_PX, "$rect")
            }
        }
    }

    @Test
    fun `the clock digits are cell grids on the hud dot tokens`() {
        val tile = DotDigits.pair("09")
        val pitch = Hud.Dot.XL_PITCH_PX
        assertEquals(11 * pitch, tile.width, "two digits and the gap column")
        assertEquals(7 * pitch, tile.height, "seven cell rows")
        assertTrue(tile.isLit(pitch + 1, 1), "0, row 0, column 1 is lit at its first lattice dot")
        assertFalse(tile.isLit(pitch, 0), "the cell corner is outside the lattice")
        assertFalse((0 until pitch).any { x -> (0 until pitch).any { y -> tile.isLit(x, y) } }, "0, row 0, col 0")
        assertFalse(lit(DotDigits.pair("00")) == lit(DotDigits.pair("88")), "digits differ")
        assertEquals(0, lit(DotDigits.pair("--")).count { it }, "not a digit: nothing lit")
    }

    @Test
    fun `colour - green only when the display is active, grey when off and when UNKNOWN`() {
        assertEquals(emptyList<String>(), colourFaults(::mirrorGreen))
        val green = up.copy(screen = ScreenOwner.OURS, ourPage = ours)
        assertTrue(mirrorScreen(green, clock, status, text).green)
        assertFalse(mirrorScreen(up, clock, status, text).green, "connected, nothing proves the display on: grey")
        assertFalse(mirrorScreen(GlassesMirror(), clock, status, text).green, "nothing known: grey")
    }

    @Test
    fun `planted - a colour rule that paints UNKNOWN green is caught`() {
        val faults = colourFaults { it.displayActive != false }
        assertTrue(faults.isNotEmpty(), "the oracle must reject an UNKNOWN-is-green rule")
        assertTrue(faults.all { "UNKNOWN" in it }, "$faults")
    }

    @Test
    fun `planted - a dashboard with a right-side text nobody sent is caught`() {
        val honest = copy(up)
        val card = TextBox("news", PageRect(CopyLayout.LEFT_W + 16, 8, 200, 62))
        val invented =
            GlassesPicture(
                PageLayout(honest.layout.texts + card, honest.layout.images),
                honest.texts + ("news" to "The Straits Times"),
                honest.images,
            )
        assertEquals(emptyList<String>(), rightSide(honest))
        assertEquals(listOf("The Straits Times"), rightSide(invented), "the oracle sees the invented card")
    }

    @Test
    fun `planted - a render order with the AI band before our page is caught`() {
        val both = up.copy(screen = ScreenOwner.OURS, ourPage = ours, ai = AiMirror(MirrorAiPhase.LISTENING))
        val aiFirst: (GlassesMirror) -> MirrorSurface = { mirror ->
            if (mirror.ai.phase == MirrorAiPhase.LISTENING) MirrorSurface.AI_WINDOW else mirrorSurface(mirror)
        }
        assertEquals(MirrorSurface.OUR_PAGE, mirrorSurface(both))
        assertFalse(aiFirst(both) == MirrorSurface.OUR_PAGE, "the oracle rejects the planted order")
    }

    /** The picture as comparable data: box ids and rects, texts, and every tile's lit pixels. */
    private fun lit(picture: GlassesPicture): List<Any> =
        listOf(picture.layout.texts, picture.layout.images, picture.texts) +
            picture.layout.images.map { lit(picture.images.getValue(it.id)) }

    /** The colour faults of [rule] over a display that is on, off and UNKNOWN; empty = the operator's rule. */
    private fun colourFaults(rule: (GlassesMirror) -> Boolean): List<String> {
        val cases =
            listOf(
                Triple("on", up.copy(screen = ScreenOwner.OURS, ourPage = ours), true),
                Triple("off", up.copy(worn = false), false),
                Triple("off by frame", up.copy(displayOn = false), false),
                Triple("UNKNOWN connected", up, false),
                Triple("UNKNOWN nothing known", GlassesMirror(), false),
            )
        return cases.filter { (_, mirror, green) -> rule(mirror) != green }.map { it.first }
    }
}
