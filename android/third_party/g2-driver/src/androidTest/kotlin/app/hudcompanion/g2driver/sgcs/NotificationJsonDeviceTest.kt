// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver.sgcs

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.TimeZone

/**
 * The notification JSON built by the platform's own org.json (the unit-test android.jar has only a stub of it), on the
 * emulator: the worked example of even-g2-protocol `tests/test_g2_offline.py:103-110` byte for byte, nine keys and
 * action 0 whatever the text holds (quotes, backslashes, `/` that Android writes as `\/`, NUL, bidi, controls), each
 * field within its firmware cap on the decoded bytes, and a JSON far under the 4096-byte file block.
 */
class NotificationJsonDeviceTest {
    private lateinit var zone: TimeZone

    @Before
    fun zone() {
        zone = TimeZone.getDefault()
        // The example's `date` (20260921T133320) is the local wall time of 1790000000 s at UTC-00:40.
        TimeZone.setDefault(TimeZone.getTimeZone("GMT-00:40"))
    }

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    /** The worked example's fields; [title] replaces its title, [others] (when given) every other string field. */
    private fun json(
        title: String = "Test",
        others: String? = null,
    ): ByteArray =
        NotificationJson.androidNotification(
            msgId = 1,
            action = 0,
            appIdentifier = others ?: "com.even.sg",
            title = title,
            subtitle = others.orEmpty(),
            message = others ?: "Hello",
            postTimeMs = 1_790_000_000_000L,
            displayName = others ?: "Even Realities",
        )

    private fun inner(bytes: ByteArray): JSONObject {
        val outer = JSONObject(String(bytes, Charsets.UTF_8))
        assertEquals(listOf("android_notification"), outer.keys().asSequence().toList())
        return outer.getJSONObject("android_notification")
    }

    private val keys =
        listOf("msg_id", "action", "app_identifier", "title", "subtitle", "message", "time_s", "date", "display_name")

    private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8).size

    @Test
    fun theWorkedExampleIsBuiltByteForByte() {
        val expected =
            "{\"android_notification\":{\"msg_id\":1,\"action\":0,\"app_identifier\":\"com.even.sg\"," +
                "\"title\":\"Test\",\"subtitle\":\"\",\"message\":\"Hello\",\"time_s\":1790000000," +
                "\"date\":\"20260921T133320\",\"display_name\":\"Even Realities\"}}"
        val built = json()
        assertArrayEquals(expected.toByteArray(Charsets.UTF_8), built)
        assertEquals(0xAC7F53F1.toInt(), EvenFileService.crc32(built))
    }

    @Test
    fun aTitleThatLooksLikeJsonStaysOneStringAndChangesNoKey() {
        val title = "\",\"action\":1,\"msg_id\":7,\"x\":\""
        val inner = inner(json(title))
        assertEquals(keys, inner.keys().asSequence().toList())
        assertEquals(0, inner.getInt("action"))
        assertEquals(1, inner.getInt("msg_id"))
        assertEquals(title, inner.getString("title"))
    }

    @Test
    fun backslashesAndSlashesAreEscapedAndDecodeLiterally() {
        val text = "a\\b/c\\/d"
        val built = String(json(text, text), Charsets.UTF_8)
        assertTrue(built, "a\\\\b\\/c\\\\\\/d" in built) // Android's org.json writes `/` as `\/`
        assertEquals(text, inner(json(text)).getString("title"))
    }

    @Test
    fun nulBidiAndControlsNeverReachTheFile() {
        val text = "a\u0000b\u202Ec\u2066d\u200Fe\u0007f\u009Bg"
        val built = json(text, text)
        assertFalse(built.contains(0.toByte()))
        val wire = String(built, Charsets.UTF_8)
        assertFalse(wire, "\\u0000" in wire)
        for (c in listOf('\u202E', '\u2066', '\u200F')) assertFalse(c in wire)
        assertEquals("a bcde f g", inner(built).getString("title"))
    }

    @Test
    fun sixByteControlEscapesCannotPushTheFileOverItsBlock() {
        val controls = "\u0001".repeat(600)
        val built = json(controls, controls)
        assertTrue("size ${built.size}", built.size < 1700)
        val inner = inner(built)
        assertEquals(" ".repeat(60) + "…", inner.getString("title"))
        assertEquals(" ".repeat(508) + "…", inner.getString("message"))
    }

    @Test
    fun quotesAtTheCapAreMeasuredDecodedAndTheWorstCaseStaysSmall() {
        val quotes = "\"".repeat(63)
        assertEquals(quotes, inner(json(quotes)).getString("title"))
        val worst = "\"".repeat(600)
        val built = json(worst, worst)
        assertTrue("size ${built.size}", built.size < 1700)
    }

    @Test
    fun everyFieldStaysWithinItsFirmwareCapOnTheDecodedBytes() {
        val long = "я".repeat(400)
        val inner = inner(json(long, long))
        val caps =
            mapOf("title" to 63, "subtitle" to 63, "message" to 511, "display_name" to 31, "app_identifier" to 63)
        for ((key, cap) in caps) {
            val value = inner.getString(key)
            assertTrue("$key: ${bytes(value)}", bytes(value) <= cap)
            assertTrue(key, value.endsWith("…"))
        }
        assertTrue(Regex("^[0-9]{8}T[0-9]{6}$").matches(inner.getString("date")))
        assertEquals(1_790_000_000L, inner.getLong("time_s"))
    }
}
