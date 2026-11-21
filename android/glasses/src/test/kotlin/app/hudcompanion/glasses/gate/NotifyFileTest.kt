// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.protocol.json.StrictJson
import app.hudcompanion.protocol.json.StrictJsonResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The notification file row `0xC5`: the reference file of the protocol fork (ithinkthisiscool-even-g2-protocol), files
 * written by a real JSON serializer (kotlinx; Android's org.json writes `/` as `\/`, so both forms are checked) and one
 * planted defect per rule.
 */
class NotifyFileTest {
    private val guard = FrameGuard()

    /** The protocol fork's tests/test_g2_offline.py:103-105: the file of the START at :115 (0xcb bytes). */
    private val reference =
        "{\"android_notification\":{\"msg_id\":1,\"action\":0,\"app_identifier\":\"com.even.sg\"," +
            "\"title\":\"Test\",\"subtitle\":\"\",\"message\":\"Hello\",\"time_s\":1790000000," +
            "\"date\":\"20260921T133320\",\"display_name\":\"Even Realities\"}}"

    private val fields: Map<String, JsonElement> =
        linkedMapOf(
            "msg_id" to JsonPrimitive(2001),
            "action" to JsonPrimitive(0),
            "app_identifier" to JsonPrimitive("org.telegram.messenger"),
            "title" to JsonPrimitive("Anna"),
            "subtitle" to JsonPrimitive("Team chat"),
            "message" to JsonPrimitive("See you at 18:30 / room 4"),
            "time_s" to JsonPrimitive(1_790_000_000L),
            "date" to JsonPrimitive("20261115T221500"),
            "display_name" to JsonPrimitive("Telegram"),
        )

    /** The file as a serializer writes it, the body [fields] with [change] applied (a null value removes the key). */
    private fun file(change: Map<String, JsonElement?> = emptyMap()): String {
        val body = LinkedHashMap(fields)
        for ((key, value) in change) if (value == null) body.remove(key) else body[key] = value
        return JsonObject(mapOf("android_notification" to JsonObject(body))).toString()
    }

    private fun allowed(json: String) = allowed(json.toByteArray(Charsets.UTF_8))

    private fun allowed(payload: ByteArray) = guard.decide(0xC5, payload).allowed

    private fun text(value: String) = JsonPrimitive(value)

    @Test
    fun `the reference file passes byte for byte and is the 203 bytes its START announces`() {
        val bytes = reference.toByteArray(Charsets.UTF_8)
        assertEquals(0xCB, bytes.size)
        assertEquals("ALLOW svc=0xC5 cmd=-1 bytes=203", guard.decide(0xC5, bytes).line)
    }

    @Test
    fun `a serializer's file passes, with a slash written plain and as an escaped slash`() {
        val plain = file()
        assertTrue(plain.contains("18:30 / room"), plain)
        assertTrue(allowed(plain))
        val escaped = plain.replace("/", "\\/")
        assertTrue(escaped.contains("18:30 \\/ room"), escaped)
        assertTrue(allowed(escaped))
    }

    @Test
    fun `an injected title stays one string value, the injected keys never reach the body`() {
        val injected = "\",\"action\":1,\"msg_id\":7,\"x\":\""
        val json = file(mapOf("title" to text(injected)))
        assertTrue(allowed(json))
        val read = StrictJson.readObject(json, 4096, 2) as StrictJsonResult.Read
        val body = read.value["android_notification"] as JsonObject
        assertEquals(9, body.size)
        assertEquals(injected, (body["title"] as JsonPrimitive).content)
        assertEquals("0", (body["action"] as JsonPrimitive).content)
        val concatenated = reference.replace("\"Test\"", "\"$injected\"")
        assertFalse(allowed(concatenated), "the same title glued in as text gives a duplicate and a 10th key")
    }

    @Test
    fun `action 1 and every action other than the integer 0 are denied`() {
        for (action in listOf(JsonPrimitive(1), JsonPrimitive(2), text("0"), JsonPrimitive(0.0), JsonPrimitive(true))) {
            assertFalse(allowed(file(mapOf("action" to action))), "action $action")
        }
        assertFalse(allowed(file().replace("\"action\":0", "\"action\":-0")), "action -0")
    }

    @Test
    fun `an extra 10th key, a missing key or a duplicate key is denied`() {
        assertFalse(allowed(file(mapOf("x" to text("1")))), "a 10th key")
        assertFalse(allowed(file(mapOf("icon" to JsonPrimitive(1)))), "a 10th key")
        for (key in fields.keys) assertFalse(allowed(file(mapOf(key to null))), "$key missing")
        val duplicate = reference.replace("\"title\":\"Test\"", "\"title\":\"Test\",\"title\":\"Other\"")
        assertFalse(allowed(duplicate), "title twice")
        val escapedTwin = reference.replace("\"title\":\"Test\"", "\"title\":\"Test\",\"titl\\u0065\":\"Other\"")
        assertFalse(allowed(escapedTwin), "title twice, once escaped")
        val action = reference.replace("\"action\":0", "\"action\":0,\"action\":1")
        assertFalse(allowed(action), "action twice")
    }

    @Test
    fun `each string field passes at its firmware byte cap and is denied one byte over it`() {
        val caps = mapOf("title" to 63, "subtitle" to 63, "message" to 511, "display_name" to 31)
        for ((key, cap) in caps) {
            assertTrue(allowed(file(mapOf(key to text("a".repeat(cap))))), "$key at $cap")
            assertFalse(allowed(file(mapOf(key to text("a".repeat(cap + 1))))), "$key at ${cap + 1}")
        }
        val name = "a." + "b".repeat(61)
        assertTrue(allowed(file(mapOf("app_identifier" to text(name)))), "package of 63 bytes")
        assertFalse(allowed(file(mapOf("app_identifier" to text(name + "c")))), "package of 64 bytes")
    }

    @Test
    fun `the caps count decoded UTF-8 bytes, not escaped text`() {
        val quotes = file(mapOf("title" to text("\"".repeat(63))))
        assertTrue(quotes.contains("\\\"".repeat(63)), "the serializer escapes each quote")
        assertTrue(allowed(quotes), "63 quotes: 126 bytes written, 63 decoded")
        assertFalse(allowed(file(mapOf("title" to text("\"".repeat(64))))), "64 quotes")
        assertTrue(allowed(file(mapOf("title" to text("\u4e2d".repeat(21))))), "21 three-byte letters = 63 bytes")
        assertFalse(allowed(file(mapOf("title" to text("\u4e2d".repeat(22))))), "22 three-byte letters = 66 bytes")
        assertTrue(allowed(file(mapOf("display_name" to text("\u0436".repeat(15) + "a")))), "31 bytes")
        assertFalse(allowed(file(mapOf("display_name" to text("\u0436".repeat(16))))), "32 bytes")
        val emoji = file(mapOf("title" to text("\uD83D\uDE00".repeat(15) + "abc")))
        assertTrue(allowed(emoji), "15 four-byte letters and 3 = 63 bytes")
    }

    @Test
    fun `msg_id passes only as an integer 1 to 2^30-1`() {
        assertTrue(allowed(file(mapOf("msg_id" to JsonPrimitive(1)))))
        assertTrue(allowed(file(mapOf("msg_id" to JsonPrimitive((1L shl 30) - 1)))))
        val bad = listOf(JsonPrimitive(0), JsonPrimitive(1L shl 30), JsonPrimitive(-1), text("7"), JsonPrimitive(1.5))
        for (id in bad) assertFalse(allowed(file(mapOf("msg_id" to id))), "msg_id $id")
        val base = file(mapOf("msg_id" to JsonPrimitive(7)))
        for (token in listOf("-7", "+7", "7.0", "7e0", "7E1", "0.7e1", "07", "7.")) {
            assertFalse(allowed(base.replace("\"msg_id\":7", "\"msg_id\":$token")), "msg_id $token")
        }
    }

    @Test
    fun `time_s passes only as an unsigned integer`() {
        assertTrue(allowed(file(mapOf("time_s" to JsonPrimitive(0)))))
        for (time in listOf(text("1790000000"), JsonPrimitive(-5), JsonPrimitive(1.0), JsonNull)) {
            assertFalse(allowed(file(mapOf("time_s" to time))), "time_s $time")
        }
        assertFalse(allowed(file(mapOf("time_s" to JsonPrimitive(0))).replace("\"time_s\":0", "\"time_s\":-0")))
        assertFalse(allowed(reference.replace("1790000000", "1.79e9")), "exponent")
    }

    @Test
    fun `a bad date or a bad package name is denied`() {
        val dates = listOf("20261115T22150", "20261115T2215000", "2026-11-15T22:15:00", "20261115t221500", "", " ")
        for (date in dates + ("\uFF12".repeat(8) + "T221500")) {
            assertFalse(allowed(file(mapOf("date" to text(date)))), date)
        }
        assertFalse(allowed(file(mapOf("date" to JsonPrimitive(20261115)))), "date as a number")
        val packages =
            listOf("telegram", "1org.telegram", "org..telegram", "org.telegram.", ".org.telegram", "org.tele-gram")
        for (name in packages + "org/telegram" + "org.telegram x" + "") {
            assertFalse(allowed(file(mapOf("app_identifier" to text(name)))), "package '$name'")
        }
        assertTrue(allowed(file(mapOf("app_identifier" to text("com.Even_2.sg")))), "letters, digits and _")
    }

    @Test
    fun `a nested value or a value of the wrong type is denied`() {
        val wrong =
            listOf(JsonObject(emptyMap()), JsonArray(emptyList()), JsonPrimitive(1), JsonPrimitive(true), JsonNull)
        for (key in listOf("title", "subtitle", "message", "display_name", "app_identifier", "date")) {
            for (value in wrong) assertFalse(allowed(file(mapOf(key to value))), "$key = $value")
        }
        assertFalse(allowed(file(mapOf("msg_id" to JsonObject(mapOf("id" to JsonPrimitive(1)))))), "msg_id object")
        val outer = JsonObject(mapOf("android_notification" to JsonObject(fields), "extra" to JsonPrimitive(1)))
        assertFalse(allowed(outer.toString()), "a second top-level key")
        assertFalse(allowed(JsonObject(mapOf("ios_notification" to JsonObject(fields))).toString()), "another root")
        assertFalse(allowed("{\"android_notification\":[]}"), "root value an array")
        assertFalse(allowed("{}"), "empty object")
    }

    @Test
    fun `a byte before the opening or after the closing brace, a BOM or a second document is denied`() {
        val good = file()
        for (bad in listOf(" $good", "$good ", "$good\n", "\n$good", "\uFEFF$good", "$good$good", "[$good]")) {
            assertFalse(allowed(bad), bad.take(3))
        }
        assertFalse(allowed(good.toByteArray() + byteArrayOf(0)), "a NUL after the closing brace")
        assertFalse(allowed(byteArrayOf(0) + good.toByteArray()), "a NUL before the opening brace")
        assertFalse(allowed(ByteArray(0)), "empty")
        assertFalse(allowed("{"), "one brace")
    }

    @Test
    fun `a raw NUL, the escape u0000, an unpaired surrogate or bad UTF-8 is denied`() {
        val good = reference.toByteArray(Charsets.UTF_8)
        val at = reference.indexOf("Test")
        assertFalse(allowed(good.copyOf().also { it[at] = 0 }), "a raw NUL in the title")
        assertFalse(allowed(reference.replace("Test", "Te\\u0000st")), "the escape u0000")
        assertFalse(allowed(reference.replace("Test", "Te\\uD800st")), "a high surrogate alone")
        assertFalse(allowed(reference.replace("Test", "Te\\uDC00st")), "a low surrogate alone")
        assertFalse(allowed(reference.replace("Test", "Te\\uDE00\\uD83Dst")), "a pair the wrong way round")
        assertTrue(allowed(reference.replace("Test", "Te\\uD83D\\uDE00st")), "an escaped pair")
        assertTrue(allowed(reference.replace("Test", "Te\\u0041st")), "an escaped letter")
        for (raw in listOf(byteArrayOf(0xC3.toByte(), 0x28), byteArrayOf(0xC0.toByte(), 0xAF.toByte()))) {
            val broken = good.copyOfRange(0, at) + raw + good.copyOfRange(at + 4, good.size)
            assertFalse(allowed(broken), raw.joinToString(" ") { "%02x".format(it) })
        }
        val surrogate = byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()) // U+D800 written as UTF-8
        assertFalse(allowed(good.copyOfRange(0, at) + surrogate + good.copyOfRange(at + 4, good.size)), "ED A0 80")
        assertFalse(allowed(reference.replace("Test", "Te\tst")), "a raw control character")
    }

    @Test
    fun `a file over 4096 bytes with every field within its cap passes this row, its START is denied`() {
        val escape = "\\u0041"
        val big =
            reference
                .replace("\"Hello\"", "\"${escape.repeat(511)}\"")
                .replace("\"Test\"", "\"${escape.repeat(63)}\"")
                .replace("\"\",", "\"${escape.repeat(63)}\",")
                .replace("\"Even Realities\"", "\"${escape.repeat(31)}\"")
        assertTrue(big.length > 4096, "${big.length}")
        assertTrue(allowed(big), "the file row bounds the decoded fields, not the file")
        val start = ByteArray(93)
        start[1] = 1 // file type 1
        start[5] = (big.length and 0xFF).toByte()
        start[6] = (big.length shr 8).toByte()
        "user/notify_whitelist.json".toByteArray().copyInto(start, 13)
        assertFalse(guard.decide(0xC4, start).allowed, "a START of ${big.length} bytes")
        start[5] = 0
        start[6] = 0x10 // 4096
        assertTrue(guard.decide(0xC4, start).allowed, "the same START at 4096 bytes")
    }

    @Test
    fun `a notification file on another service and a START on 0xC5 are denied`() {
        val bytes = reference.toByteArray(Charsets.UTF_8)
        for (service in listOf(0x04, 0xC4, 0x07, 0xE0)) {
            assertFalse(guard.decide(service, bytes).allowed, "svc=$service")
        }
        val head = byteArrayOf(0, 1, 0, 0, 0, 0xCB.toByte(), 0, 0, 0, 1, 2, 3, 4)
        val start = head + "user/notify_whitelist.json".toByteArray()
        assertFalse(allowed(start.copyOf(93)), "a START on the data service")
        assertFalse(allowed(byteArrayOf(0x01)), "a DATA command on the data service")
    }
}
