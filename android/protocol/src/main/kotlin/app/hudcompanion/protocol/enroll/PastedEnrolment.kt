// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.enroll

/** Why pasted text gave no input for [EnrolmentPayload.parse] (shown by name on the paste screen; no input text). */
public enum class PasteRefusal {
    TOO_LARGE,
    NO_LINK,
    TWO_LINKS,
}

/**
 * Pasted text (M45): a chat app's "Copy" gives the whole message, so the one `wayfinch://enroll#<base64url>` link is
 * taken out of it. Format characters (Unicode category Cf: zero-width space, BOM, soft hyphen, direction marks) are
 * dropped first, so an invisible character never splits or pads the link. Exactly one distinct link: that link goes
 * to the strict parser unchanged. Two or more distinct links: refused (the user cannot tell which one is meant). No
 * link: text that is only the bare JSON (Unicode spaces around it) still goes to the parser, anything else is refused.
 * The parser itself stays strict.
 */
public object PastedEnrolment {
    /** Pasted text longer than this (in UTF-16 units) is refused before any search. */
    public const val MAX_CHARS: Int = 16 * 1024
    private val link = Regex("wayfinch://enroll#[A-Za-z0-9_-]+")

    /** The parse of the one link (or bare JSON) in [text], or why there is none. Never throws. */
    public fun read(text: String): Pasted {
        if (text.length > MAX_CHARS) return Pasted.Refused(PasteRefusal.TOO_LARGE)
        val visible = text.filterNot { Character.getType(it) == Character.FORMAT.toInt() }
        val links = link.findAll(visible).map { it.value }.toSet()
        val bare = visible.trim { it.isWhitespace() }
        return when {
            links.size > 1 -> Pasted.Refused(PasteRefusal.TWO_LINKS)
            links.size == 1 -> Pasted.Read(EnrolmentPayload.parse(links.single()))
            bare.startsWith("{") -> Pasted.Read(EnrolmentPayload.parse(bare))
            else -> Pasted.Refused(PasteRefusal.NO_LINK)
        }
    }

    /**
     * [read] for the paste screen: the payload, or null and the refusal's name (a [PasteRefusal] or the parser's
     * [EnrolmentRefusal]; never input text).
     */
    public fun parsedOrReason(text: String): Pair<EnrolmentPayload.Parsed?, String> =
        when (val read = read(text)) {
            is Pasted.Refused -> null to read.reason.name
            is Pasted.Read -> (read.payload as? EnrolmentPayload.Parsed) to refusalName(read.payload)
        }

    private fun refusalName(payload: EnrolmentPayload): String =
        (payload as? EnrolmentPayload.Refused)?.reason?.name.orEmpty()

    /** The outcome of [read]: the strict parser's result, or a refusal before the parser. */
    public sealed interface Pasted {
        /** The parser's result for the one link (or bare JSON) found. */
        public data class Read(
            public val payload: EnrolmentPayload,
        ) : Pasted

        /** No single link in the text. */
        public data class Refused(
            public val reason: PasteRefusal,
        ) : Pasted
    }
}
