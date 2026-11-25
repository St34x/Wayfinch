// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver.sgcs

import app.hudcompanion.g2driver.G2Structure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source checks of the notification family: one JSON builder, by `org.json.JSONObject` only (never a string template
 * or concatenation), every string field through its firmware cap, the file services written by the file service only,
 * and the driver's connect restart sending the controls only while the stored config is on.
 */
class NotificationSourceTest {
    private val sgcs = File(G2Structure.moduleDir, "src/main/kotlin/app/hudcompanion/g2driver/sgcs")
    private val protocol = File(sgcs, "EvenNotificationProtocol.kt").readText()
    private val mainSources =
        File(G2Structure.moduleDir, "src/main/kotlin").walk().filter { it.isFile && it.extension == "kt" }.toList()

    /** The body of `object NotificationJson`: from its line to the end of the file (it is the file's last object). */
    private val jsonBuilder = protocol.substring(protocol.indexOf("internal object NotificationJson"))

    @Test
    fun `the notification JSON is built by org json JSONObject only`() {
        assertEquals(2, Regex("""org\.json\.JSONObject\(\)""").findAll(jsonBuilder).count())
        assertEquals(9, Regex("""\n\s*\.put\("""").findAll(jsonBuilder.substringBefore("return")).count())
        for (banned in listOf("\"{", "\\\"", "buildString", "StringBuilder", "\${", "+ \"", "\" +", "format(\"{")) {
            assertTrue(banned !in jsonBuilder.substringAfter("val body"), "the JSON builder holds $banned")
        }
    }

    @Test
    fun `only the notification builder names the notification JSON object`() {
        val holders = mainSources.filter { "android_notification" in it.readText() }.map { it.name }
        assertEquals(listOf("EvenNotificationProtocol.kt"), holders)
    }

    @Test
    fun `every string field passes its firmware cap`() {
        for (
        (key, cap) in
        listOf(
            "app_identifier" to "APP_ID_BYTES",
            "title" to "TITLE_BYTES",
            "subtitle" to "SUBTITLE_BYTES",
            "message" to "MESSAGE_BYTES",
            "display_name" to "DISPLAY_NAME_BYTES",
        )
        ) {
            assertTrue(
                Regex(
                    """\.put\("$key", NotificationText\.fit\(\w+, NotificationText\.$cap\)\)""",
                ).containsMatchIn(jsonBuilder),
                key,
            )
        }
    }

    @Test
    fun `only the file service sends on 0xC4 and 0xC5`() {
        val senders = mainSources.filter { Regex("""send\(0xC[45]\.toByte\(\)""").containsMatchIn(it.readText()) }
        assertEquals(listOf("EvenFileService.kt"), senders.map { it.name })
    }

    @Test
    fun `the connect restart sends the controls only while the stored config is on`() {
        val g2 = G2Structure.source
        val connect =
            g2.substring(
                g2.indexOf("private fun setFullyConnected()"),
                g2.indexOf("private fun setControllerFullyConnected()"),
            )
        assertTrue("if (notificationConfig.enabled) restartNotificationSession()" in connect, connect)
        assertEquals(1, Regex("""restartNotificationSession\(\)""").findAll(connect).count())
        val calls = Regex("""(?<!fun )restartNotificationSession\(\)""").findAll(g2).count()
        assertEquals(3, calls, "the connect restart, configureNativeNotifications and the re-arm of a dead session")
    }
}
