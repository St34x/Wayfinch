// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * QA T1.354a, the phone half of the differential: the same `qa-354a/cases.json` the server's
 * `test_qa_t1_354a_approval_request.py` runs. Each case is a complete server-to-device `approval.request` frame with
 * the verdict the task text demands (`ok` / `refuse`), written independently of the Developer's tests. The three cases
 * in [documented] are the phone's documented gaps (`DOC-minLength`, `DOC-uniqueItems`, android/protocol/README.md): it
 * accepts them, the server refuses them.
 */
class CodecQaApprovalRequestParityTest {
    private val documented =
        setOf("refuse/choices/deny-twice", "refuse/forText/empty", "refuse/cwd/empty")

    private val cases: JsonArray = readCases()

    private fun readCases(): JsonArray {
        val stream = CodecQaApprovalRequestParityTest::class.java.getResourceAsStream("/qa-354a/cases.json")
        val text = requireNotNull(stream).readBytes().decodeToString()
        return Json.parseToJsonElement(text).jsonArray
    }

    private fun JsonElement.field(key: String): String = jsonObject.getValue(key).jsonPrimitive.content

    private fun verdict(case: JsonElement): String =
        if (inspect(case.field("t"), Direction.S2D) is CodecResult.Ok) "ok" else "refuse"

    @Test
    fun `the phone codec gives the verdict of the spec on every case of the shared oracle`() {
        val wrong = cases.filter { verdict(it) != it.field("expect") }.map { it.field("n") }
        assertEquals(documented.toList().sorted(), wrong.sorted())
    }

    @Test
    fun `the oracle is large and covers refusals and acceptances`() {
        val verdicts = cases.map { it.field("expect") }
        assertTrue(verdicts.count { it == "refuse" } > 150)
        assertTrue(verdicts.count { it == "ok" } >= 15)
    }

    @Test
    fun `an old frame offering only once or lacking source is refused with INVALID_FRAME`() {
        val old = cases.filter { it.field("n").startsWith("refuse/old/") }
        assertEquals(3, old.size)
        for (case in old) {
            assertEquals(RefusalCode.INVALID_FRAME, refusalOf(inspect(case.field("t"), Direction.S2D)).code)
        }
    }
}
