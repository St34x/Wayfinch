// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

/** `type:path` -> max UTF-8 bytes: the limits table of protocol/README.md. */
@Suppress("MagicNumber") // the numbers are the data of the table
internal val byteLimits: Map<String, Int> =
    mapOf(
        "msg.in:text" to 2048,
        "msg.in:replyTo.text" to 2048,
        "msg.in:replyTo.file.name" to 255,
        "msg.out:text" to 2048,
        "msg.out:longRef.fullText" to 4096,
        "msg.out:file.name" to 255,
        "approval.request:summary" to 300,
        "approval.request:detail" to 4000,
        "approval.request:forText" to 200,
        "approval.request:cwd" to 512,
        "clarify.request:question" to 2000,
        "clarify.request:choices[]" to 200,
        "clarify.response:answer" to 2000,
        "meeting.start:prepTerms[]" to 100,
        "meeting.hint:text" to 180,
        "error:message" to 500,
        "skill.result:error" to 500,
        "hello:appVersion" to 64,
        "hello:glasses.model" to 64,
        "hello:glasses.fw" to 64,
        "meeting.state:provider" to 64,
        "audio.chunk:chunk" to 31_744,
        "meeting.audio:chunk" to 31_744,
    )

/** The limit of `msg.out.text` when the frame carries a `longRef`. */
internal const val LONG_REF_TEXT_BYTES = 512
