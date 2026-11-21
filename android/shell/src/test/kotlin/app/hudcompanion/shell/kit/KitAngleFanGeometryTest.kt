// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import app.hudcompanion.uitokens.generated.Color.Phone
import app.hudcompanion.uitokens.generated.Color.PhoneDark
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * The geometry, the drag and the steps of the angle fan (design settings-subpages section 4), with no view: the box the
 * view lays out, where the handle and the value sit, which touch is the handle's, what angle a touch is, when a drag
 * sends, what a TalkBack step does, and the colours of the zone.
 */
class KitAngleFanGeometryTest {
    private val ends = 0..60

    /** The fan of a card's inner width [widthDp] at density 1, the widest value half [valueHalf] dp wide. */
    private fun fan(
        widthDp: Float = 348f,
        valueHalf: Float = 20f,
        dp: Float = 1f,
    ) = FanGeometry(ends, FanBox(widthDp * dp, dp, TITLE_LINE * dp, valueHalf * dp))

    @Test
    fun `at 412 dp the radius is 240 and the box about 285 dp high`() {
        val fan = fan()
        assertEquals(52f, fan.pivotX, 0.001f)
        assertEquals(240f, fan.radius, 0.001f)
        assertEquals(255.02f, fan.pivotY, 0.02f)
        assertEquals(285.27f, fan.heightPx, 0.02f)
    }

    @Test
    fun `at 360 dp the radius is 188`() {
        assertEquals(188f, fan(widthDp = 296f).radius, 0.001f)
    }

    @Test
    fun `a wider value label, from a larger font, shrinks the radius so 60 degrees is not cut`() {
        val wide = fan(valueHalf = 60f)
        assertEquals(200f, wide.radius, 0.001f)
        // the far right of the value label at 0 degrees is the box's edge
        val value = wide.value(0)
        assertEquals(348f, value.x + 60f, 0.001f)
        assertTrue(fan(valueHalf = 10f).radius == fan().radius, "a narrow label keeps the 56 dp room")
    }

    @Test
    fun `the head is 48 dp at x 0 with its lens row on the pivot and 4 dp below the box`() {
        val fan = fan()
        assertEquals(fan.pivotY - 21.75f, fan.headTop, 0.001f)
        assertEquals(fan.heightPx, fan.headTop + 48f + 4f, 0.001f)
    }

    @Test
    fun `the handle sits on the arc at its angle, on the 0 degree line at 0`() {
        val fan = fan()
        val flat = fan.handle(0)
        assertEquals(fan.pivotX + 240f, flat.x, 0.001f)
        assertEquals(fan.pivotY, flat.y, 0.001f)
        val top = fan.handle(60)
        assertEquals(fan.pivotX + 240f * cos(Math.PI.toFloat() / 3), top.x, 0.01f)
        assertEquals(fan.pivotY - 240f * sin(Math.PI.toFloat() / 3), top.y, 0.01f)
    }

    @Test
    fun `the 15 degree line is 1_5 dp and the other lines keep their dp`() {
        assertEquals(1.5f, FanDp.ANGLE_LINE, 0.0001f)
        assertEquals(1.5f, fan(dp = 1f).dp * FanDp.ANGLE_LINE, 0.0001f)
        assertEquals(3f, fan(dp = 2f).dp * FanDp.ANGLE_LINE, 0.0001f)
        assertEquals(2, FanDp.LINE)
        assertEquals(1, FanDp.HAIRLINE)
        assertEquals(4f, fan(dp = 2f).scaled(FanDp.LINE), 0.0001f)
    }

    @Test
    fun `the value is centred 36 dp outside the arc on the ray of the angle`() {
        val fan = fan()
        val at = fan.value(0)
        assertEquals(fan.pivotX + 240f + 36f, at.x, 0.001f)
        assertEquals(fan.pivotY, at.y, 0.001f)
    }

    @Test
    fun `a touch on the handle gives its own angle back, for every degree and at any density`() {
        for (dp in listOf(1f, 2.625f, 3f)) {
            val fan = fan(dp = dp)
            for (angle in ends) {
                val at = fan.handle(angle)
                assertEquals(angle, fan.angleAt(at.x, at.y), "angle $angle at density $dp")
            }
        }
    }

    @Test
    fun `an angle is the touch's angle around the pivot, rounded to a whole degree and clamped`() {
        val fan = fan()

        fun at(degrees: Double): Int? {
            val x = fan.pivotX + (100 * cos(Math.toRadians(degrees))).toFloat()
            val y = fan.pivotY - (100 * sin(Math.toRadians(degrees))).toFloat()
            return fan.angleAt(x, y)
        }
        assertEquals(14, at(14.4))
        assertEquals(15, at(14.6))
        assertEquals(0, at(-20.0), "below the 0 degree line")
        assertEquals(60, at(75.0), "steeper than the far edge")
        assertEquals(60, at(120.0), "behind the pivot, above")
        assertEquals(0, at(-120.0), "behind the pivot, below")
        assertNull(fan.angleAt(fan.pivotX, fan.pivotY), "on the pivot there is no angle")
    }

    @Test
    fun `only the 48 dp target of the handle is the handle`() {
        val fan = fan()
        val at = fan.handle(15)
        assertTrue(fan.hitsHandle(15, at.x, at.y))
        assertTrue(fan.hitsHandle(15, at.x + 23.9f, at.y - 23.9f))
        assertFalse(fan.hitsHandle(15, at.x + 24.1f, at.y))
        assertFalse(fan.hitsHandle(15, at.x, at.y + 24.1f))
        val other = fan.handle(30)
        assertFalse(fan.hitsHandle(15, other.x, other.y), "elsewhere on the arc is not the handle")
        assertFalse(fan.hitsHandle(15, fan.pivotX, fan.pivotY))
    }

    @Test
    fun `a tick and a label stand every label step from the first angle up to the last`() {
        val fan = fan()
        assertEquals(listOf(0, 10, 20, 30, 40, 50, 60), fan.labelled(10))
        assertEquals(listOf(0, 25, 50), fan.labelled(25))
    }

    @Test
    fun `the haptic is a tick at each drawn tick and a stronger one at both ends`() {
        fun tick(
            old: Int,
            new: Int,
        ) = fanTick(old, new, ends, 10)
        assertEquals(SliderTick.NONE, tick(14, 15))
        assertEquals(SliderTick.NONE, tick(20, 20))
        assertEquals(SliderTick.TEN, tick(9, 10))
        assertEquals(SliderTick.TEN, tick(29, 30))
        assertEquals(SliderTick.TEN, tick(11, 9))
        assertEquals(SliderTick.EDGE, tick(59, 60))
        assertEquals(SliderTick.EDGE, tick(1, 0))
        assertEquals(SliderTick.EDGE, tick(40, 60), "reaching an end is the end's tick")
    }

    @Test
    fun `a TalkBack step is 5 degrees up or down and stops at the ends`() {
        assertEquals(20, fanStep(15, 1, 5, ends))
        assertEquals(10, fanStep(15, -1, 5, ends))
        assertEquals(60, fanStep(58, 1, 5, ends))
        assertEquals(0, fanStep(2, -1, 5, ends))
        assertEquals(60, fanStep(60, 1, 5, ends))
    }

    @Test
    fun `twelve swipes cover the range`() {
        val up = generateSequence(0) { fanStep(it, 1, 5, ends) }.takeWhile { it < 60 }.count()
        assertEquals(12, up)
    }

    @Test
    fun `a drag sends at once, then at most every 300 ms, then the final angle on release`() {
        val fan = fan()
        val drag = KitFanDrag(fan, 15)

        fun touch(
            degrees: Int,
            at: Long,
        ): FanStep {
            val p = fan.point(100f, degrees.toFloat())
            return drag.move(p.x, p.y, at)
        }
        assertEquals(FanStep(20, changed = true, send = true), touch(20, 0))
        assertEquals(FanStep(21, changed = true, send = false), touch(21, 100))
        assertEquals(FanStep(21, changed = false, send = false), touch(21, 150))
        assertEquals(FanStep(22, changed = true, send = true), touch(22, 300))
        assertEquals(FanStep(23, changed = true, send = false), touch(23, 350))
        assertEquals(23, drag.up(), "the last angle was not sent")
    }

    @Test
    fun `a drag that sent its last angle has nothing more to send, a drag that changed nothing sends nothing`() {
        val fan = fan()
        val sent = KitFanDrag(fan, 15)
        val to = fan.point(100f, 30f)
        assertTrue(sent.move(to.x, to.y, 0).send)
        assertNull(sent.up())
        assertNull(KitFanDrag(fan, 15).up(), "a touch on the handle that never moved")
        val still = fan.point(100f, 15f)
        assertFalse(KitFanDrag(fan, 15).move(still.x, still.y, 0).changed)
    }

    @Test
    fun `a drag that goes out and comes back inside the interval still sends the angle it ends on`() {
        val fan = fan()
        val drag = KitFanDrag(fan, 15)
        val out = fan.point(100f, 30f)
        val back = fan.point(100f, 15f)
        assertTrue(drag.move(out.x, out.y, 0).send)
        assertFalse(drag.move(back.x, back.y, 100).send)
        assertEquals(15, drag.up(), "the glasses have 30, the handle is at 15")
    }

    @Test
    fun `a spec needs a range, and steps of at least a degree`() {
        val texts = KitAngleFanTexts("Angle", { "$it" }, { "$it" }, "Zone")
        assertThrows(IllegalArgumentException::class.java) { KitAngleFanSpec(60, 0, 10, 5, texts) }
        assertThrows(IllegalArgumentException::class.java) { KitAngleFanSpec(0, 60, 0, 5, texts) }
        assertThrows(IllegalArgumentException::class.java) { KitAngleFanSpec(0, 60, 10, 0, texts) }
        assertEquals(60, KitAngleFanSpec(0, 60, 10, 5, texts).max)
    }

    @Test
    fun `the zone is the yellow attention in the light theme and the grey surface_variant in the dark one`() {
        assertEquals(Phone.ATTENTION.toInt(), FanColours.zone(night = false))
        assertEquals(PhoneDark.SURFACE_VARIANT.toInt(), FanColours.zone(night = true))
        assertNotEquals(FanColours.zone(night = false), FanColours.zone(night = true))
    }

    @Test
    fun `the muted labels are readable on the zone in both themes`() {
        val light = contrast(Phone.MUTED, Phone.ATTENTION)
        assertTrue(light >= TEXT_MIN, "light $light")
        val dark = contrast(PhoneDark.MUTED, PhoneDark.SURFACE_VARIANT)
        assertTrue(dark >= TEXT_MIN, "dark $dark")
    }

    private fun contrast(
        a: Long,
        b: Long,
    ): Double {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun luminance(argb: Long): Double {
        fun channel(shift: Int): Double {
            val c = ((argb shr shift) and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    private companion object {
        const val TITLE_LINE = 28f
        const val TEXT_MIN = 4.5
    }
}
