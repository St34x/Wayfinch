// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Every service id the vendored driver can put on the wire is classified by the guard: allowed or denied by name. */
class GuardCompletenessTest {
    private val driverFile =
        File("../third_party/g2-driver/src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt")
    private val driver = driverFile.readText()

    /** The `ServiceID` entries and the `serviceId = 0x..` literals of the driver source. */
    private fun serviceIds(source: String): Set<Int> {
        val enumBody = source.substringAfter("private enum class ServiceID(").substringBefore("companion object")
        val entries = Regex("""^\s*[A-Z_0-9]+\(0x([0-9A-Fa-f]{2})""", RegexOption.MULTILINE).findAll(enumBody)
        val literals = Regex("""serviceId = 0x([0-9A-Fa-f]{2})""").findAll(source)
        return (entries + literals).map { it.groupValues[1].toInt(16) }.toSet()
    }

    @Test
    fun `the driver source is read and holds the known service ids`() {
        val ids = serviceIds(driver)
        val known = listOf(0x01, 0x03, 0x04, 0x07, 0x08, 0x09, 0x0C, 0x0D, 0x10, 0x80, 0x81, 0xE0)
        assertTrue(ids.containsAll(known), "$ids")
        assertTrue(ids.size >= 13, "$ids")
    }

    @Test
    fun `every service id of the driver is classified by the guard`() {
        assertEquals(emptySet<Int>(), serviceIds(driver) - FrameGuard.CLASSIFIED_SERVICES)
    }

    @Test
    fun `a service id planted in a copy of the driver source is found unclassified`() {
        val planted = driver.replace("DASHBOARD(0x01),", "DASHBOARD(0x01),\n    RING(0x42),")
        assertEquals(setOf(0x42), serviceIds(planted) - FrameGuard.CLASSIFIED_SERVICES)
    }

    @Test
    fun `the services the driver sends after auth are denied by name, not by absence`() {
        val denied = FrameGuard.DENIED_COMMANDS
        assertEquals(setOf(1), denied[0x10])
        assertEquals(setOf(0), denied[0x0D])
        assertEquals(null, denied[0x0C], "0x0C cmd 2 is a widget row: only the exact list frame passes (WidgetRowTest)")
        assertEquals(setOf(2), FrameGuard.ALLOWED[0x0C])
        assertEquals(setOf(19), denied[0xE0], "IMU control is denied by name; the image and mic rows are allowed")
        assertFalse(FrameGuard.ALLOWED.containsKey(0x10) || FrameGuard.ALLOWED.containsKey(0x0D))
    }
}
