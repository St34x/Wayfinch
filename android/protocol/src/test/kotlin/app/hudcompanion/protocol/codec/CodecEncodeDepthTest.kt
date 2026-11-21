// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.SkillCallBody
import app.hudcompanion.protocol.generated.SkillManifestBody
import app.hudcompanion.protocol.generated.SkillResultBody
import app.hudcompanion.protocol.generated.decodeEnvelope
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** An object that nests [levels] levels (itself = 1), built without recursion. */
private fun nested(levels: Int): JsonObject {
    var value = JsonObject(emptyMap())
    repeat(levels - 1) { value = JsonObject(mapOf("a" to value)) }
    return value
}

/** `encodeOutgoing` takes frames the caller built, so a deep open field must not reach the recursive encoder. */
class CodecEncodeDepthTest {
    @Test
    fun `a frame with an open field nested too deep is refused before it is encoded, on a small stack`() {
        val result = decodeEnvelope(fixtureText("valid", "skill.result.json"))
        val manifest = decodeEnvelope(fixtureText("valid", "skill.manifest.json"))
        val call = decodeEnvelope(fixtureText("valid", "skill.call.json"))
        val asResult = result.body as SkillResultBody
        val asManifest = manifest.body as SkillManifestBody
        val asCall = call.body as SkillCallBody
        onStack(512) {
            for (levels in listOf(33, 100_000)) {
                val deep = nested(levels)
                val output = encodeOutgoing(result.copy(body = asResult.copy(output = deep)))
                assertRefused(RefusalCode.FRAME_TOO_DEEP, "body.output", output)
                val skills = encodeOutgoing(manifest.copy(body = asManifest.copy(skills = listOf(deep))))
                assertRefused(RefusalCode.FRAME_TOO_DEEP, "body.skills[]", skills)
                val args = encodeOutgoing(call.copy(body = asCall.copy(args = deep)))
                assertRefused(RefusalCode.FRAME_TOO_DEEP, "body.args", args)
            }
        }
    }

    @Test
    fun `an open field of 32 levels is encoded`() {
        val result = decodeEnvelope(fixtureText("valid", "skill.result.json"))
        val body = (result.body as SkillResultBody).copy(output = nested(32))
        assertTrue(onStack(512) { encodeOutgoing(result.copy(body = body)) } is CodecResult.Ok)
    }
}
