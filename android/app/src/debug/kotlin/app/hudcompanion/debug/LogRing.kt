// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import app.hudcompanion.service.RingKind
import java.io.File
import java.io.IOException

internal const val RING_FILE = "log-ring.txt"
private const val DEFAULT_LINES = 500
private val EVENT_LINE = Regex("""([0-9]{1,15}) ([A-Z_]{1,24}) (-?[0-9]{1,9})""")

/** One ring entry: when, what kind (a fixed set, never free text) and a numeric code. */
internal data class LogEvent(
    val timeMillis: Long,
    val kind: Kind,
    val code: Int,
) {
    /** The kinds an entry may have (T1.377b: the link and service ones are written by [recordService]); others drop. */
    enum class Kind { ABOUT_OPEN, LINK_UP, LINK_DOWN, SERVICE_START, SERVICE_STOP }

    fun line(): String = "$timeMillis ${kind.name} $code"

    companion object {
        /** The event of a line that has exactly the shape written by [line] and a known kind, else null. */
        fun parse(line: String): LogEvent? {
            val (time, name, code) = EVENT_LINE.matchEntire(line)?.destructured ?: return null
            val kind = Kind.entries.firstOrNull { it.name == name }
            val millis = time.toLongOrNull()
            val number = code.toIntOrNull()
            return if (kind != null && millis != null && number != null) LogEvent(millis, kind, number) else null
        }
    }
}

/**
 * The app log ring: the last [maxLines] events in one file. The file holds numbers and kind names only, so nothing the
 * app handles (token, code, payload, message) can enter it; lines of another shape are ignored on read. One lock for
 * every instance: the About screen and the service write the same file from different threads (T1.377b).
 */
internal class LogRing(
    private val file: File,
    private val maxLines: Int = DEFAULT_LINES,
) {
    fun append(event: LogEvent) {
        synchronized(LOCK) {
            val kept = events().takeLast(maxLines - 1).map { it.line() } + event.line()
            val part = File(file.path + ".part")
            part.writeText(kept.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
            if (!part.renameTo(file)) throw IOException("cannot replace ${file.name}")
        }
    }

    fun events(): List<LogEvent> =
        synchronized(LOCK) {
            if (file.isFile) file.readLines(Charsets.UTF_8).mapNotNull(LogEvent::parse) else emptyList()
        }

    /** [append] for a caller that must go on without the ring (the About screen): false if the file is not written. */
    fun tryAppend(event: LogEvent): Boolean =
        try {
            append(event)
            true
        } catch (_: IOException) {
            false
        }

    private companion object {
        val LOCK = Any()
    }
}

/**
 * T1.377b: the writer of the service and link kinds. [kind] names a [LogEvent.Kind] (a test holds the two enums
 * together); false when the ring file cannot be written, which the service ignores.
 */
internal fun LogRing.recordService(
    kind: RingKind,
    code: Int,
    timeMillis: Long,
): Boolean = tryAppend(LogEvent(timeMillis, LogEvent.Kind.valueOf(kind.name), code))
