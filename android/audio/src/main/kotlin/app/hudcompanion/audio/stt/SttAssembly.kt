// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.stt

/** What a stream gives the caller: the words so far (replaced each time) and the end of the utterance. */
public sealed interface SttEvent {
    public data class Words(
        val text: String,
    ) : SttEvent

    public data object EndOfUtterance : SttEvent
}

/**
 * Why a stream failed: [SPEECH] is the speech failure, [REVOKED] a revocation (no fallback, wipe the key). A provider
 * HTTP 403 on the upgrade is a speech failure: the provider refused the key, and only our server revokes a device.
 */
public enum class SttFailure {
    SPEECH,
    REVOKED,
    ;

    public companion object {
        private const val NORMAL_CLOSE = 1000
        private const val REVOKED_CLOSE = 4403

        /** The failure for a close code or an HTTP status of the stream; null for a normal close. */
        public fun forClose(code: Int): SttFailure? =
            when (code) {
                NORMAL_CLOSE -> null
                REVOKED_CLOSE -> REVOKED
                else -> SPEECH
            }
    }
}

/**
 * A stream failure. The message is the failure name only: no provider text, no words, no frame content. [recoverable]:
 * the provider's own error frame says the stream, not the request, failed (408 `request_timeout`, any 5xx): a new
 * stream can go on; every other code (400, 401, 402, 403, 429, ...) and a frame that is not JSON stay failures.
 */
public class SttStreamException(
    public val failure: SttFailure,
    public val providerCode: Int? = null,
) : Exception(failure.name) {
    public val recoverable: Boolean
        get() = providerCode == REQUEST_TIMEOUT || providerCode in SERVER_ERRORS

    private companion object {
        const val REQUEST_TIMEOUT = 408
        val SERVER_ERRORS = 500..599
    }
}

/**
 * One stream's state: the start message (once), and the frames in -> [SttEvent]s out. Not thread-safe. [fillers], when
 * given, takes the filler words out of every text this stream reports (the finals and the live tail alike).
 */
public class SttAssembly(
    private val params: SonioxStreamParams,
    private val fillers: FillerFilter? = null,
) {
    private val finals = StringBuilder()
    private var lastWords = ""
    private var started = false
    private var removedEnded = 0
    private var removedRunning = 0

    public var finished: Boolean = false
        private set

    /**
     * How many fillers [fillers] took out of this stream's text as it stands: every ended utterance plus the latest
     * text of the running one (a count, never a word); null when the stream has no filter.
     */
    public val removed: Int? get() = fillers?.let { removedEnded + removedRunning }

    /**
     * The final (confirmed) part of the utterance's words at the last [SttEvent.Words] this assembly gave, fillers
     * taken out like the words (each new [SttEvent.Words] sets it). The follow-up rule reads it: a final token is a
     * real phrase.
     */
    public var settled: String = ""
        private set

    public fun start(): String {
        check(!started) { "the start message is built once per stream" }
        started = true
        return SonioxProtocol.startMessage(params)
    }

    /** Reads one response frame; a bad frame or an error response throws [SttStreamException] and changes nothing. */
    public fun accept(frame: String): List<SttEvent> {
        val root = parse(frame)
        if (root[SonioxFields.ERROR_CODE] != null) {
            throw SttStreamException(SttFailure.SPEECH, (root[SonioxFields.ERROR_CODE] as? Double)?.toInt())
        }
        val tokens = tokens(root)
        if (root[SonioxFields.FINISHED] == true) finished = true
        return if (tokens.isEmpty()) emptyList() else assemble(tokens)
    }

    /**
     * The words of one response: all finals of the utterance so far plus the latest non-final tail (the tail is
     * replaced by each response, docs.soniox.com/stt/rt/real-time-transcription). An `<end>` token ends the utterance:
     * its words go out, then [SttEvent.EndOfUtterance], and the finals start empty for the next utterance of the same
     * stream (tokens after `<end>` in the same response belong to it), so a second utterance shows only its own text.
     */
    private fun assemble(tokens: List<Token>): List<SttEvent> {
        val events = mutableListOf<SttEvent>()
        val tail = StringBuilder()
        for (token in tokens) {
            when {
                token.text == SonioxFields.TOKEN_END -> endUtterance(events, tail)
                token.text == SonioxFields.TOKEN_FIN -> Unit
                token.final -> finals.append(token.text)
                else -> tail.append(token.text)
            }
        }
        words(events, tail)
        return events
    }

    private fun endUtterance(
        events: MutableList<SttEvent>,
        tail: StringBuilder,
    ) {
        words(events, tail)
        events += SttEvent.EndOfUtterance
        finals.setLength(0)
        tail.setLength(0)
        lastWords = ""
        removedEnded += removedRunning
        removedRunning = 0
    }

    private fun words(
        events: MutableList<SttEvent>,
        tail: CharSequence,
    ) {
        val raw = finals.toString() + tail
        val (cleaned, count) = fillers?.cleanCounted(raw) ?: (raw to 0)
        removedRunning = count
        val text = cleaned.trim()
        if (text.isNotEmpty() && text != lastWords) {
            lastWords = text
            settled = (fillers?.clean(finals.toString()) ?: finals.toString()).trim()
            events += SttEvent.Words(text)
        }
    }

    private class Token(
        val text: String,
        val final: Boolean,
    )

    private fun parse(frame: String): Map<*, *> {
        if (frame.length > SonioxFields.MAX_FRAME_CHARS) bad()
        val root =
            try {
                StrictJson.parse(frame)
            } catch (_: IllegalArgumentException) {
                bad()
            }
        return root as? Map<*, *> ?: bad()
    }

    private fun tokens(root: Map<*, *>): List<Token> {
        val raw = root[SonioxFields.TOKENS] ?: return emptyList()
        return (raw as? List<*> ?: bad()).map { item ->
            val fields = item as? Map<*, *> ?: bad()
            Token(fields[SonioxFields.TEXT] as? String ?: bad(), fields[SonioxFields.IS_FINAL] == true)
        }
    }

    private fun bad(): Nothing = throw SttStreamException(SttFailure.SPEECH)
}
