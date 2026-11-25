// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

/** The most UTF-16 units one code point takes (a surrogate pair). */
private const val UNITS_PER_CODE_POINT = 2

/** One character of an agent's label or `about` (`welcome.agents[]`): any but the control and bidi override ones. */
private const val AGENT_LABEL_CHAR = """[^\u0000-\u001f\u007f-\u009f\u2028\u2029\u202a-\u202e\u2066-\u2069]"""

/**
 * One character of a reply channel's label (`reply.channel.channels[]`): any but the control, line separator and bidi
 * ones (the bidi marks U+061C, U+200E, U+200F too, unlike [AGENT_LABEL_CHAR]).
 */
private const val CHANNEL_LABEL_CHAR =
    """[^\u0000-\u001f\u007f-\u009f\u061c\u200e\u200f\u2028\u2029\u202a-\u202e\u2066-\u2069]"""

/** One character of a file's display name (`msg.out.file.name`): as [CHANNEL_LABEL_CHAR], and no `/` or `\`. */
private const val FILE_NAME_CHAR =
    """[^\u0000-\u001f\u007f-\u009f\u061c\u200e\u200f\u2028\u2029\u202a-\u202e\u2066-\u2069/\\]"""

/**
 * A repeated group of a pattern, matched without the regex engine's loop (`java.util.regex` recurses once per
 * iteration of a group with a variable-length body): [text] is cut at [separator], the first part must match [first],
 * every other part [next], and there must be at least [minNext] of them.
 */
internal class Repeat(
    private val separator: Char,
    first: String,
    next: String,
    private val minNext: Int,
) {
    private val firstPart = Regex(first)
    private val nextPart = Regex(next)

    fun matches(text: String): Boolean {
        val parts = text.split(separator)
        return parts.size > minNext && firstPart.matches(parts[0]) && parts.drop(1).all { nextPart.matches(it) }
    }
}

/**
 * The schema's pattern without `^` and `$` (a full match needs neither and refuses a trailing `\n`) and its
 * `maxLength`, which [accepts] checks first: the work per field is bounded by the schema, not by the frame. The
 * schema counts `maxLength` in code points: a text over twice [maxChars] UTF-16 units is over it in any case, and the
 * code points of a shorter one are counted, so the two agent label patterns (any character but the control and bidi
 * override ones) take a character outside the BMP like the server does. [repeat] matches the same language as
 * [schema] for the two patterns that end in a repeated group.
 */
internal class FieldPattern(
    val schema: String,
    val maxChars: Int,
    private val repeat: Repeat? = null,
) {
    private val regex = Regex(schema)

    fun accepts(text: String): Boolean =
        text.length <= maxChars * UNITS_PER_CODE_POINT &&
            text.codePointCount(0, text.length) <= maxChars &&
            matchesShape(text)

    /** The pattern alone, without the length bound: only a test calls this with a text over [maxChars]. */
    internal fun matchesShape(text: String): Boolean = repeat?.matches(text) ?: regex.matches(text)

    /** The schema's regex itself, for the test that compares it with [matchesShape] on short texts. */
    internal fun matchesSchemaRegex(text: String): Boolean = regex.matches(text)
}

/** Pattern name -> the schema's pattern and `maxLength` (`protocol/envelope.schema.json`; a test compares both). */
@Suppress("MagicNumber") // the numbers are the data of the table
internal val patterns: Map<String, FieldPattern> =
    mapOf(
        "ulid" to FieldPattern("""[0-7][0-9A-HJKMNP-TV-Z]{25}""", 26),
        "opaqueId" to FieldPattern("""[A-Za-z0-9._:-]+""", 128),
        "timestamp" to
            FieldPattern(
                """[0-9]{4}-(?:(?:0[13578]|1[02])-(?:0[1-9]|[12][0-9]|3[01])|(?:0[469]|11)-(?:0[1-9]|[12][0-9]|30)""" +
                    """|02-(?:0[1-9]|1[0-9]|2[0-9]))T(?:[01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9](?:\.[0-9]{1,9})?""" +
                    """(?:Z|[+-](?:0[0-9]|1[0-3]):[0-5][0-9]|[+-]14:00)""",
                35,
            ),
        "lane" to FieldPattern("""[a-z][a-z0-9_-]{0,31}""", 32),
        "langTag" to
            FieldPattern(
                """[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*""",
                35,
                Repeat('-', first = "[A-Za-z]{2,3}", next = "[A-Za-z0-9]{2,8}", minNext = 0),
            ),
        "code" to FieldPattern("""[a-z][a-z0-9_]{0,63}""", 64),
        "skillName" to
            FieldPattern(
                """[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+""",
                128,
                Repeat('.', first = "[a-z][a-z0-9_]*", next = "[a-z][a-z0-9_]*", minNext = 1),
            ),
        "platform" to FieldPattern("""[a-z][a-z0-9_-]{0,31}""", 32),
        "profile" to FieldPattern("""[a-z0-9][a-z0-9_-]{0,63}""", 64),
        "approvalProfile" to FieldPattern("""[a-z][a-z0-9_-]{0,31}""", 32),
        "toolName" to FieldPattern("""[A-Za-z][A-Za-z0-9_.-]{0,63}""", 64),
        "base64Chunk" to
            FieldPattern("""(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?""", 31_744),
        "manifestHash" to FieldPattern("""[A-Za-z0-9:_-]+""", 128),
        "chatId" to FieldPattern("""glasses:[a-z][a-z0-9_-]{0,31}""", 40),
        "sttEndpoint" to
            FieldPattern("""wss://[a-z0-9][a-z0-9.-]{1,98}[a-z0-9](/[A-Za-z0-9._~/-]{0,100})?""", 207),
        "sttToken" to FieldPattern("""[A-Za-z0-9._~+/=:-]{16,512}""", 512),
        "sttModel" to FieldPattern("""[A-Za-z0-9._-]{1,64}""", 64),
        "agentName" to FieldPattern("$AGENT_LABEL_CHAR{1,64}", 64),
        "agentAbout" to FieldPattern("$AGENT_LABEL_CHAR{1,120}", 120),
        "channelLabel" to FieldPattern("$CHANNEL_LABEL_CHAR{1,64}", 64),
        "fileName" to FieldPattern("$FILE_NAME_CHAR{1,255}", 255),
        "mediaType" to FieldPattern("""[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]*/[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]*""", 255),
    )

/** Pattern name -> the `type:path` fields it covers (`*` = the frame itself): every patterned field of the schema. */
internal val patternFields: Map<String, String> =
    mapOf(
        "ulid" to "*:id *:corr meeting.start:meetingId meeting.audio:meetingId meeting.control:meetingId " +
            "meeting.state:meetingId meeting.hint:meetingId voice.session:sessionId voice.token:sessionId " +
            "msg.in:stt.sessionId msg.in:partOf msg.in:attachments[].fileId msg.out:file.fileId msg.in:replyTo.id",
        "opaqueId" to "welcome:deviceId audio.start:clipId audio.chunk:clipId audio.end:clipId msg.out:notice.ref " +
            "msg.out:longRef.id long.status:id approval.request:approvalId approval.response:approvalId " +
            "clarify.request:clarifyId clarify.response:clarifyId card.state:approvalId card.state:clarifyId " +
            "skill.call:callId skill.result:callId skill.cancel:callId meeting.hint:hintId",
        "timestamp" to
            "*:ts welcome:serverTime approval.request:expiresAt approval.request:requestedAt " +
            "voice.token:grant.expiresAt weather.current:fetched_at msg.out:file.expiresAt",
        "lane" to "*:lane welcome:lanes[] welcome:agents[].lane",
        "langTag" to "msg.in:langHint meeting.start:langHints[] voice.token:grant.config.languageHints[]",
        "code" to "meeting.state:error error:code",
        "skillName" to "skill.call:skill",
        "platform" to
            "msg.out:longRef.channel hud.state:longChannel reply.channel:current reply.channel:channels[].platform " +
            "reply.channel.set:platform",
        "profile" to "msg.out:longRef.profile msg.out:agent welcome:agents[].profile",
        "approvalProfile" to "approval.request:profile",
        "toolName" to "approval.request:tool",
        "base64Chunk" to "audio.chunk:chunk meeting.audio:chunk",
        "manifestHash" to "hello:manifestHash",
        "chatId" to "msg.out:chatId agent.status:chatId",
        "sttEndpoint" to "voice.token:grant.endpoint",
        "sttToken" to "voice.token:grant.token",
        "sttModel" to "voice.token:grant.config.model",
        "agentName" to "welcome:agents[].name",
        "agentAbout" to "welcome:agents[].about",
        "channelLabel" to "reply.channel:channels[].label",
        "fileName" to "msg.out:file.name msg.in:replyTo.file.name",
        "mediaType" to "msg.out:file.mime",
    )

/** The fields that refuse Unicode bidi control characters (U+061C, U+200E, U+200F, U+202A-U+202E, U+2066-U+2069). */
internal const val BIDI_FIELDS =
    "approval.request:summary approval.request:detail approval.request:forText approval.request:cwd " +
        "clarify.request:question clarify.request:choices[]"
internal val bidiControls = Regex("""[\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]""")
