// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.protocol.generated.HelloGlasses

/** Server frames as JSON text for the T1.24b tests; the `msg.out` text is planted so a log test can look for it. */
object Frames {
    const val PLANTED_TEXT = "planted-frame-text-5c2e"
    private const val ID = "01JABCDEFGHJKMNPQRSTVWXYZ0"
    private const val TS = "2026-10-26T10:00:00Z"
    private const val HEAD = """{"v":1,"id":"$ID","ts":"$TS","""

    val hello = HelloInfo("0.1.0", "sha256:${"a".repeat(64)}", HelloGlasses("G2", "1.2.3"))

    fun welcome(
        resumeFrom: Long,
        maxFrame: Long = 65_536,
    ): String =
        HEAD + """"type":"welcome","body":{"deviceId":"dev-1","serverTime":"$TS","lanes":["assistant"],""" +
            """"limits":{"maxFrame":$maxFrame,"maxAudioSec":30},"resumeFrom":$resumeFrom}}"""

    fun msgOut(
        seq: Long,
        text: String = PLANTED_TEXT,
    ): String =
        HEAD + """"type":"msg.out","seq":$seq,"body":{"kind":"answer","text":"$text",""" +
            """"chatId":"glasses:assistant","final":true}}"""

    fun ping(): String = HEAD + """"type":"ping","body":{}}"""

    /** An S→D `error` (the server's answer to a bad `hello` is `unsupported_version`, without `seq`). */
    fun error(
        code: String = "unsupported_version",
        seq: Long? = null,
    ): String {
        val numbered = seq?.let { """"seq":$it,""" }.orEmpty()
        return HEAD + """"type":"error",$numbered"body":{"code":"$code","message":"$PLANTED_TEXT"}}"""
    }

    /** The `upToSeq` of each `ack` among [texts], in order. */
    fun acks(texts: List<String>): List<Long> =
        texts.filter { "\"type\":\"ack\"" in it }.map {
            ACK
                .find(it)
                ?.groupValues
                ?.get(1)
                ?.toLong() ?: -1L
        }

    private val ACK = Regex(""""upToSeq":(\d+)""")
}
