// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import kotlin.math.abs
import kotlin.random.Random

/** The place that leaves the location code: never more than 2 decimals, rounded half up, nothing else readable. */
class CoarsePointTest {
    private val halfStep = 0.005 + 1e-9

    private fun decimals(value: Double): Int =
        BigDecimal(value.toString()).stripTrailingZeros().scale().coerceAtLeast(0)

    @Test
    fun `a fix is rounded half up to 2 decimals`() {
        val paris = checkNotNull(CoarsePoint.of(48.856613, 2.352222))
        assertEquals(48.86, paris.lat)
        assertEquals(2.35, paris.lon)
        val edge = checkNotNull(CoarsePoint.of(0.125, -0.125))
        assertEquals(0.13, edge.lat)
        assertEquals(-0.13, edge.lon)
        val south = checkNotNull(CoarsePoint.of(-33.868819, 151.209295))
        assertEquals(-33.87, south.lat)
        assertEquals(151.21, south.lon)
    }

    @Test
    fun `never more than 2 decimals leave the module, for 20 000 random fixes and the edges`() {
        val random = Random(20261116)
        val edges = listOf(90.0 to 180.0, -90.0 to -180.0, 0.0 to 0.0, 1e-9 to -1e-9, 45.005 to 7.995)
        val fixes = List(20_000) { random.nextDouble(-90.0, 90.0) to random.nextDouble(-180.0, 180.0) } + edges
        fixes.forEach { (lat, lon) ->
            val point = checkNotNull(CoarsePoint.of(lat, lon))
            assertTrue(decimals(point.lat) <= CoarsePoint.DECIMALS, "lat $lat -> ${point.lat}")
            assertTrue(decimals(point.lon) <= CoarsePoint.DECIMALS, "lon $lon -> ${point.lon}")
            assertTrue(abs(point.lat - lat) <= halfStep && abs(point.lon - lon) <= halfStep, "$lat, $lon")
        }
    }

    @Test
    fun `a value that is no place gives no point, and the text form shows no number`() {
        listOf(Double.NaN to 0.0, 0.0 to Double.POSITIVE_INFINITY, 90.01 to 0.0, 0.0 to -180.01).forEach { (lat, lon) ->
            assertNull(CoarsePoint.of(lat, lon), "$lat, $lon")
        }
        val text = checkNotNull(CoarsePoint.of(48.856613, 2.352222)).toString()
        assertFalse(text.any { it.isDigit() }, text)
    }

    @Test
    fun `one step of the rounding is about 1 km`() {
        val a = checkNotNull(CoarsePoint.of(48.85, 2.35))
        val b = checkNotNull(CoarsePoint.of(48.86, 2.35))
        assertEquals(1.11, a.km(b), 0.01)
        assertEquals(0.0, a.km(a), 1e-9)
    }
}
