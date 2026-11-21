// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The link service's notification has no button (operator decision: the stop control is the switch in the app) and
 * the string table has no stop label: a source rule that holds without a device, with planted negatives. The device
 * row (zero actions on the built notification) is in `LinkServiceInstrumentedTest`.
 */
class LinkServiceNotificationRulesTest {
    private val serviceFile = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/service/LinkService.kt")
    private val strings = File(androidRoot, "app/src/main/res/values")
    private val action =
        Regex(
            """\baddAction\b|Notification\.Action|Action\.Builder|setActions\b|PendingIntent\.getService""",
        )

    private fun problems(
        service: String,
        stringFiles: List<String>,
    ): List<String> =
        buildList {
            action.findAll(service).forEach { add("LinkService.kt: ${it.value}") }
            if (stringFiles.any { """name="app_link_stop"""" in it }) add("strings: app_link_stop")
        }

    private fun stringFiles(): List<String> {
        val files = strings.listFiles { f -> f.extension == "xml" }.orEmpty()
        return files.map { it.readText() }
    }

    @Test
    fun `the link notification builds no action and no stop label exists`() {
        val service = serviceFile.readText()
        assertTrue("linkNotification" in service, "the notification builder moved: the rule would pass vacuously")
        assertTrue(stringFiles().isNotEmpty(), "no string files read")
        assertEquals(emptyList<String>(), problems(service, stringFiles()))
    }

    @Test
    fun `a planted action, pending service intent and stop label fail the rule`() {
        val service = serviceFile.readText()
        val plants =
            listOf(
                ".build()\n        }" to ".addAction(null).build()\n        }",
                "return base(context)" to "Notification.Action.Builder(); return base(context)",
                "return base(context)" to "PendingIntent.getService(); return base(context)",
            )
        plants.forEach { (old, new) ->
            assertTrue(old in service, "the plant site '$old' moved: the plant would test nothing")
            val planted = service.replaceFirst(old, new)
            assertTrue(problems(planted, stringFiles()).isNotEmpty(), "a planted '$new' passed")
        }
        assertTrue(problems(service, stringFiles() + """<string name="app_link_stop">Stop</string>""").isNotEmpty())
    }
}
