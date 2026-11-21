// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Spec B-73 / B-75 / B-77: the JSON event lines of `glasses-log.jsonl`, their masking and the unbounded file. */
class GlassesJsonLogTest {
    @Test
    fun `a phone line becomes one JSON object with ts, up, ev and its fields in order`() {
        val json = JsonLine.of("t=1700 up=42 ev=bt_state bt=off", 0L, "line")
        assertEquals("""{"ts":1700,"up":42,"ev":"bt_state","bt":"off"}""", json)
    }

    @Test
    fun `a drop record without up and ev gets the given uptime and the drop event`() {
        val json = JsonLine.of("t=5 arm=left gatt_status=8 reason=gatt_lost fw=L2.0.1,R2.0.1", 99L, "drop")
        assertEquals(
            """{"ts":5,"up":99,"ev":"drop","arm":"left","gatt_status":"8","reason":"gatt_lost","fw":"L2.0.1,R2.0.1"}""",
            json,
            "status codes and firmware texts are kept",
        )
    }

    @Test
    fun `a glasses-layer line that starts with ev= becomes that event with its fields, any other stays msg`() {
        val json = JsonLine.text(1700L, 42L, "ev=keepalive dir=rx arm=L latency_ms=45 rssi=-61")
        assertEquals(
            """{"ts":1700,"up":42,"ev":"keepalive","dir":"rx","arm":"L","latency_ms":"45","rssi":"-61"}""",
            json,
        )
        val text = JsonLine.text(1L, 2L, "link: write_fail arm=RIGHT status=133")
        assertEquals("""{"ts":1,"up":2,"ev":"glasses","msg":"link: write_fail arm=RIGHT status=133"}""", text)
        assertEquals("""{"ts":1,"up":2,"ev":"glasses","msg":"ev= x=1"}""", JsonLine.text(1L, 2L, "ev= x=1"))
    }

    @Test
    fun `an address keeps only its last 3 bytes`() {
        assertEquals("dev=**:**:**:DD:EE:FF", JsonLine.maskAddress("dev=AA:BB:CC:DD:EE:FF"))
        assertEquals("**:**:**:dd:ee:ff", JsonLine.maskAddress("aa-bb-cc-dd-ee-ff"))
        val json = JsonLine.of("t=1 ev=x mac=AA:BB:CC:DD:EE:FF", 0L, "line")
        assertFalse(json.contains("AA:BB:CC"), json)
        assertTrue(json.contains("\"mac\":\"**:**:**:DD:EE:FF\""), json)
        val text = JsonLine.text(1L, 2L, "G2: seen 11:22:33:44:55:66")
        assertFalse(text.contains("11:22:33"), text)
    }

    @Test
    fun `transcript, answer and token fields never reach the file`() {
        val json = JsonLine.of("t=1 ev=turn transcript=hello answer=world token=abc text=x status=200", 0L, "line")
        for (word in listOf("hello", "world", "abc", "transcript", "answer", "token", "\"text\"")) {
            assertFalse(json.contains(word), "$word in $json")
        }
        assertTrue(json.contains("\"status\":\"200\""), json)
    }

    @Test
    fun `quotes, backslashes and control characters are escaped`() {
        assertEquals("\"a\\\"b\\\\c\\u000a\"", JsonLine.quote("a\"b\\c\n"))
        assertEquals("""{"ts":3,"up":4,"ev":"glasses","msg":"say \"hi\""}""", JsonLine.text(3L, 4L, "say \"hi\""))
    }

    @Test
    fun `the file keeps every line, no size bound by default`(
        @TempDir dir: File,
    ) {
        val file = JsonLogFile(File(dir, JsonLogFile.FILE_NAME))
        val count = DropRing.MAX_LINES + DropRing.SLACK + 1
        repeat(count) { file.append(JsonLine.of("t=$it ev=x", 0L, "line")) }
        val lines = file.lines()
        assertEquals(count, lines.size, "spec B-77: unlimited")
        assertEquals("""{"ts":0,"up":0,"ev":"x"}""", lines.first())
    }

    @Test
    fun `a failed write loses that line only and counts it`(
        @TempDir dir: File,
    ) {
        val before = JsonLogFile.dropped
        JsonLogFile(dir).append("{}") // a directory: the write fails
        assertEquals(before + 1, JsonLogFile.dropped)
    }

    @Test
    fun `the file name is the one of the spec`() {
        assertEquals("glasses-log.jsonl", JsonLogFile.FILE_NAME)
    }
}
