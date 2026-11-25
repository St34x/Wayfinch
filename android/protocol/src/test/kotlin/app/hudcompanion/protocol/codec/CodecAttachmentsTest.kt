// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.FileKind
import app.hudcompanion.protocol.generated.MsgInAttachmentsItem
import app.hudcompanion.protocol.generated.MsgInBody
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.MsgOutFile
import app.hudcompanion.protocol.generated.WelcomeBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val FILE_A = "01JABCDEFGHJKMNPQRSTVWXYZ1"
private const val FILE_B = "01JABCDEFGHJKMNPQRSTVWXYZ2"

private fun fileFrame(
    name: String = "report.pdf",
    mime: String = "application/pdf",
): String =
    frameText(
        "msg.out",
        """{"kind":"answer","text":"File","chatId":"glasses:assistant","final":true,"file":{"fileId":"$FILE_A",""" +
            """"name":${quoted(name)},"size":3,"mime":${quoted(mime)},"kind":"document",""" +
            """"expiresAt":"2026-10-04T18:00:00Z"}}""",
        ""","seq":8""",
    )

private fun attachmentsFrame(
    text: String,
    attachments: String?,
): String {
    val files = attachments?.let { ""","attachments":$it""" }.orEmpty()
    return frameText("msg.in", """{"text":${quoted(text)},"origin":"typed"$files}""")
}

/** The attachment fields of protocol level 4 on the phone's codec (protocol/README.md, "Attachments"). */
class CodecAttachmentsTest {
    @Test
    fun `a file answer decodes to its id, name, size, mime, kind and expiry`() {
        val result = decodeIncoming(fixtureText("valid", "msg.out-file.json")) as CodecResult.Ok<Envelope>
        val file = (result.value.body as MsgOutBody).file
        val expected =
            MsgOutFile(FILE_A, "report.pdf", 3_145_728, "application/pdf", FileKind.DOCUMENT, "2026-10-04T18:00:00Z")
        assertEquals(expected, file)
    }

    @Test
    fun `a welcome carries the upload cap`() {
        val result = decodeIncoming(fixtureText("valid", "welcome-max-upload.json")) as CodecResult.Ok<Envelope>
        assertEquals(2_147_483_648L, (result.value.body as WelcomeBody).limits.maxUpload)
    }

    @Test
    fun `a file name with a path separator, control, line or bidi character, empty or over 255 is an invalid frame`() {
        val bad =
            listOf(
                "a/b.pdf",
                "../../shared_prefs/x.xml",
                "a\\b.pdf",
                "a\u0000b.pdf",
                "a\u001bb",
                "a\u0085b",
                "a\nb",
                "a\u2028b",
                "report\u202efdp.exe",
                "a\u2066b",
                "a\u200fb",
                "\u061cab",
                "",
                "a".repeat(256),
            )
        for (name in bad) {
            assertEquals(RefusalCode.INVALID_FRAME, refusalOf(decodeIncoming(fileFrame(name = name))).code, name)
        }
        assertTrue(decodeIncoming(fileFrame(name = "Фото 2026.jpg")) is CodecResult.Ok)
        assertTrue(decodeIncoming(fileFrame(name = "a".repeat(255))) is CodecResult.Ok)
    }

    @Test
    fun `a file name over 255 UTF-8 bytes is field too long`() {
        val text = fixtureText("codec-invalid", "s2d-msg-out-file-name-256b-cyrillic.json")
        assertEquals(RefusalCode.FIELD_TOO_LONG, refusalOf(decodeIncoming(text)).code)
        val atLimit = fixtureText("codec-valid", "s2d-msg-out-file-name-255b-cyrillic.json")
        assertTrue(decodeIncoming(atLimit) is CodecResult.Ok)
    }

    @Test
    fun `a mime off the type and subtype pattern is an invalid frame`() {
        for (mime in listOf("applicationpdf", "text/plain; charset=utf-8", "*/*", "image/png\n", "a".repeat(256))) {
            assertEquals(RefusalCode.INVALID_FRAME, refusalOf(decodeIncoming(fileFrame(mime = mime))).code, mime)
        }
        assertTrue(decodeIncoming(fileFrame(mime = "application/vnd.android.package-archive")) is CodecResult.Ok)
    }

    @Test
    fun `the phone sends attachments and an empty text only with them`() {
        val ok = inspect(attachmentsFrame("", """[{"fileId":"$FILE_A"},{"fileId":"$FILE_B"}]"""), Direction.D2S)
        val body = (ok as CodecResult.Ok<Envelope>).value.body as MsgInBody
        assertEquals(listOf(MsgInAttachmentsItem(FILE_A), MsgInAttachmentsItem(FILE_B)), body.attachments)
        val thirtyThree =
            (0 until 33).joinToString(",", "[", "]") { """{"fileId":"01JABCDEFGHJKMNPQRSTV${"%05d".format(it)}"}""" }
        val bad =
            listOf(
                attachmentsFrame("", null),
                attachmentsFrame("look", "[]"),
                attachmentsFrame("look", """[{"fileId":"$FILE_A"},{"fileId":"$FILE_A"}]"""),
                attachmentsFrame("look", """[{"fileId":"$FILE_A"},{"fileId":"not-a-ulid"}]"""),
                attachmentsFrame("look", thirtyThree),
            )
        for (text in bad) {
            assertEquals(RefusalCode.INVALID_FRAME, refusalOf(inspect(text, Direction.D2S)).code, text)
        }
    }

    @Test
    fun `a file answer travels server to device only`() {
        assertTrue(inspect(fixtureText("valid", "msg.out-file.json"), Direction.D2S) is CodecResult.Refused)
        assertTrue(inspect(fixtureText("valid", "msg.in-attachments.json"), Direction.S2D) is CodecResult.Refused)
    }
}
