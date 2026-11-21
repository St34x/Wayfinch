// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.content.Context
import java.io.File

/**
 * T1.450 (spec B-73, B-75): one JSON object per line for `files/glasses-log.jsonl`, in every build. A log line of the
 * link layer (`t=<wall ms> up=<uptime ms> ev=<event> key=value ...`, or a drop record `t=... arm=...` with no `ev`)
 * becomes `{"ts":<wall ms>,"up":<uptime ms>,"ev":"<event>", "<key>":"<value>", ...}`. Masking (B-75): a Bluetooth
 * address keeps only its last 3 bytes (`**:**:**:DD:EE:FF`); a field named like a text (transcript, answer, token,
 * text) is dropped whole; status codes and firmware texts are kept as they are. Pure.
 */
internal object JsonLine {
    private val ADDRESS = Regex("""(?<![0-9A-Fa-f:-])(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f])""")
    private val TEXT_KEYS = setOf("text", "transcript", "answer", "token", "reply", "prompt")

    /** The JSON line of one key=value [line]; [up] and [ev] fill a line that has no `up=` / `ev=` of its own. */
    fun of(
        line: String,
        up: Long,
        ev: String,
    ): String {
        val fields = fields(line)
        val ts = fields.remove("t")?.toLongOrNull()
        val upMs = fields.remove("up")?.toLongOrNull() ?: up
        val event = fields.remove("ev") ?: ev
        return json(ts, upMs, event, fields)
    }

    /**
     * The JSON line of one free-text log line of the glasses layer (already masked by `:glasses`), as `msg`; a line
     * that starts with `ev=<name>` (an event of the link layer, `ev=keepalive arm=L ...`) is that event with its
     * key=value fields instead, at [wallMs] / [upMs].
     */
    fun text(
        wallMs: Long,
        upMs: Long,
        msg: String,
    ): String {
        val fields = if (msg.startsWith(EVENT_HEAD)) fields(msg) else LinkedHashMap()
        return when (val event = fields.remove("ev")?.takeIf { it.isNotEmpty() }) {
            null -> json(wallMs, upMs, "glasses", linkedMapOf("msg" to msg))
            else -> json(wallMs, upMs, event, fields)
        }
    }

    /** B-75: a Bluetooth address keeps its last 3 bytes. */
    fun maskAddress(value: String): String =
        value.replace(ADDRESS) { m ->
            val bytes = m.value.split(':', '-')
            "**:**:**:" + bytes.takeLast(LAST_BYTES).joinToString(":")
        }

    /**
     * B-75 for one free-text trace line of the voice chain (T1.458): every `key=value` word whose key names a text or a
     * secret ([SECRET_KEYS]: transcript, answer, token, key, ...) is dropped whole, and a Bluetooth address keeps its
     * last 3 bytes. The voice trace holds ids, sizes and counters only; this is the net under it, applied before the
     * file.
     */
    fun safeText(line: String): String {
        val kept = line.split(' ').filterNot { it.substringBefore('=', "").lowercase() in SECRET_KEYS }
        return maskAddress(kept.joinToString(" "))
    }

    /** The keys [safeText] drops: the text keys of the drop records plus the voice chain's secrets. */
    private val SECRET_KEYS = setOf("text", "transcript", "answer", "token", "key", "secret", "words", "question")

    private fun fields(line: String): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        for (token in line.trim().split(' ')) {
            val eq = token.indexOf('=')
            if (eq <= 0) continue
            val key = token.substring(0, eq)
            if (key.lowercase() !in TEXT_KEYS) out[key] = token.substring(eq + 1)
        }
        return out
    }

    private fun json(
        ts: Long?,
        up: Long,
        ev: String,
        fields: Map<String, String>,
    ): String {
        val head = "\"ts\":${ts ?: "null"},\"up\":$up,\"ev\":${quote(ev)}"
        val rest = fields.entries.joinToString("") { ",${quote(it.key)}:${quote(maskAddress(it.value))}" }
        return "{$head$rest}"
    }

    /** A JSON string: quotes, backslashes and control characters escaped. */
    fun quote(value: String): String {
        val b = StringBuilder(value.length + 2).append('"')
        for (c in value) {
            when {
                c == '"' -> b.append("\\\"")
                c == '\\' -> b.append("\\\\")
                c < ' ' -> b.append("\\u").append(c.code.toString(HEX).padStart(HEX_DIGITS, '0'))
                else -> b.append(c)
            }
        }
        return b.append('"').toString()
    }

    private const val LAST_BYTES = 3
    private const val EVENT_HEAD = "ev="
    private const val HEX_DIGITS = 4
    private const val HEX = 16
}

/**
 * The glasses event log file `files/glasses-log.jsonl` (spec B-73): appended, every build, release too. Spec B-77 /
 * rule R10: no size bound (none is set by default; no bound setting exists yet). Not thread-safe: one writer thread
 * ([DropLog]'s). A failed write (disk full) loses that line only and counts it in [dropped].
 */
internal class JsonLogFile(
    private val file: File,
) {
    fun append(line: String) {
        runCatching { file.appendText(line + "\n") }.onFailure { lost() }
    }

    fun lines(): List<String> = if (file.exists()) file.readLines() else emptyList()

    companion object {
        const val FILE_NAME = "glasses-log.jsonl"

        /** Lines lost to a failed write since the process started (B-73 `disk full -> dropped, counter`). */
        @Volatile var dropped = 0L
            private set

        private fun lost() {
            dropped++
        }

        fun of(context: Context): JsonLogFile = JsonLogFile(File(context.applicationContext.filesDir, FILE_NAME))
    }
}
