// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The link notification's text has one source, [linkText]: the In case words while docked on a live link
 * (in case, with the charging state), else the link words of spec B-22 and NOTIF-1 (`Waiting for glasses`), word
 * for word (texts from the resource file). The service's builder line is pinned as text (a JVM test cannot build a
 * `Notification`).
 */
class LinkServiceTextTest {
    private val service = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/service/LinkService.kt").readText()
    private val strings = File(androidRoot, "app/src/main/res/values/strings_link.xml").readText()

    private fun resource(name: String) =
        Regex("""<string name="$name">([^<]*)</string>""")
            .find(strings)
            .let { checkNotNull(it) { "no string $name" } }
            .groupValues[1]
            .replace("%%", "%")

    private fun number(
        name: String,
        value: Int,
    ) = resource(name).replace("%1\$d", value.toString())

    private val case =
        CaseFormats(
            { number("app_link_glasses_in_case_charging_level", it) },
            { number("app_link_glasses_in_case_level", it) },
            resource("app_link_glasses_in_case_charging"),
            resource("app_link_glasses_in_case"),
        )

    private val link =
        LinkFormats(
            BatteryFormats(
                { number("app_link_battery_g2", it) },
                resource("app_link_battery_g2_unknown"),
                { number("app_link_battery_r1", it) },
                resource("app_link_battery_r1_unknown"),
            ),
            GlassesFormats(
                { resource("app_link_glasses_" + it.name.lowercase()) },
                { number("app_link_glasses_reconnecting_in", it) },
                { state, battery ->
                    resource("app_link_glasses_with_battery").replace("%1\$s", state).replace("%2\$s", battery)
                },
            ),
            case,
        )

    private val connected = GlassesStatus(GlassesWord.CONNECTED)
    private val waiting = GlassesStatus(GlassesWord.WAITING)

    @Test
    fun `the notification builder takes its text from the one formatter and from nothing else`() {
        val texts = Regex("""\.setContentText\(([^\n]*)\)\n""").findAll(service).map { it.groupValues[1] }.toList()
        assertEquals(listOf("linkText(LinkFormats.of(context), reading)"), texts)
        assertFalse(service.contains("caseText("), "the service calls no second text source")
        assertFalse(service.contains("batteryText("), "the battery-only text is not the notification text")
    }

    @Test
    fun `one text per state, the In case words while docked and the link words otherwise`() {
        val docked = LinkBattery.Reading(connected = true, g2 = 80, glasses = connected, inCase = true)
        val table =
            listOf(
                docked.copy(charging = true) to "In case · charging 80%",
                docked to "In case · 80%",
                docked.copy(g2 = null, charging = true) to "In case · charging",
                docked.copy(g2 = null) to "In case",
                docked.copy(inCase = false) to "Connected · G2: 80%",
                docked.copy(inCase = null) to "Connected · G2: 80%",
                docked.copy(connected = false, glasses = waiting) to "Waiting for glasses",
                LinkBattery.Reading(g2 = 80, glasses = waiting) to "Waiting for glasses",
                LinkBattery.Reading(g2 = 80) to "G2: 80%",
                LinkBattery.Reading(g2 = 80, inCase = true) to "G2: 80%",
            )
        table.forEach { (reading, text) -> assertEquals(text, linkText(link, reading), reading.toString()) }
    }
}
