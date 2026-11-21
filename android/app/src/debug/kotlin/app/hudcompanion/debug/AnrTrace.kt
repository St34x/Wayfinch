// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Bytes read from one trace stream at most. */
internal const val TRACE_READ_LIMIT = 256 * 1024
private const val MAIN_FRAMES = 48
private const val HOLDER_FRAMES = 24
private const val MAX_FRAME_CHARS = 256
private const val MAX_DESC_CHARS = 160
private const val CHUNK = 8192
private const val UNKNOWN = "?"

private val ALLOWED_PREFIXES =
    "app.hudcompanion android androidx com.android java javax kotlin kotlinx dalvik libcore okhttp3 okio sun"
        .split(' ')
        .map { "$it." }
private val THREAD = Regex("""".*" .*\btid=([0-9]{1,6})\b.*""")
private val LOCK = Regex("""- waiting to lock .* held by thread ([0-9]{1,6})""")
private val LOCK_OUT = Regex("""lock held-by=[0-9]{1,6}""")
private val JAVA_FRAME =
    Regex(
        """at ((?:[A-Za-z_$][A-Za-z0-9_$]*\.)+)[A-Za-z_$<][A-Za-z0-9_$<>-]*""" +
            """\(([A-Za-z0-9_$-]{1,64}\.(java|kt)|Unknown Source):[0-9]{1,6}\)""",
    )
private val NATIVE_FRAME = Regex("""native: #[0-9]{1,4} pc [0-9a-f]{1,16} +(\S+).*""")
private val SAFE_LIB = Regex("""[A-Za-z0-9_.+-]{1,64}""")
private val DESC_CHARS = Regex("""[A-Za-z0-9 .,:;()_/#=+-]{1,$MAX_DESC_CHARS}""")
private val DOTTED_NAME = Regex("""[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)+""")
private val LONG_DIGITS = Regex("""[0-9]{8}""")

/**
 * The reduced main-thread trace of an ANR exit, for the log bundle. From the platform's ANR dump only the `"main"`
 * thread block is read: its frames (at most 48), then, when it waits for a lock, `lock held-by=<tid>` and the holder
 * thread's frames (at most 24). A Java frame is kept as `<class>.<method>(<file>:<line>)` only when the class is in an
 * allowed package, a native frame only as `native <name>.so`; any other frame becomes `?`. Thread names, addresses,
 * `Cmd line`, the build fingerprint, paths and every other line are dropped.
 */
internal object AnrTrace {
    fun reduce(lines: Sequence<String>): List<String> {
        val blocks = threadBlocks(lines)
        val main = blocks.firstOrNull { it.main }
        val holder = main?.heldBy
        val held = blocks.firstOrNull { it.tid == holder && it !== main }?.frames.orEmpty()
        return when {
            main == null -> emptyList()
            holder == null -> main.frames
            else -> main.frames + "lock held-by=$holder" + held
        }
    }

    /** Reduced frames of a stream: at most [TRACE_READ_LIMIT] bytes read, always closed; none if absent or broken. */
    fun framesOf(open: () -> InputStream?): List<String> =
        try {
            open()?.use { reduce(readCapped(it).lineSequence()) }.orEmpty()
        } catch (_: IOException) {
            emptyList()
        }

    /** True for a value of a shape [reduce] writes (the bundle checks every frame again). */
    fun isReduced(frame: String): Boolean {
        val lib = frame.removePrefix("native ").removeSuffix(".so")
        val native = frame == "native $lib.so" && SAFE_LIB.matches(lib)
        return frame == UNKNOWN || native || LOCK_OUT.matches(frame) || javaFrame("at $frame") == frame
    }

    /**
     * An exit description through its allowlist shape: at most 160 characters of `[A-Za-z0-9 .,:;()_/#=+-]`, without
     * `://`, `@`, a run of 8 or more digits or a dotted name outside the allowed packages; anything else is `?`.
     */
    fun description(text: String?): String =
        text?.takeIf {
            DESC_CHARS.matches(it) &&
                "://" !in it &&
                '@' !in it &&
                !LONG_DIGITS.containsMatchIn(it) &&
                DOTTED_NAME.findAll(it).all { name -> allowedName(name.value) }
        } ?: UNKNOWN
}

private class ThreadBlock(
    val tid: String,
    val main: Boolean,
) {
    val frames = mutableListOf<String>()
    var heldBy: String? = null

    fun take(line: String) {
        val limit = if (main) MAIN_FRAMES else HOLDER_FRAMES
        if (line.startsWith("at ") || line.startsWith("native: ")) {
            if (frames.size < limit) frames += frameOf(line)
        } else if (heldBy == null) {
            heldBy = LOCK.matchEntire(line)?.groupValues?.get(1)
        }
    }
}

private fun threadBlocks(lines: Sequence<String>): List<ThreadBlock> {
    val blocks = mutableListOf<ThreadBlock>()
    var current: ThreadBlock? = null
    for (raw in lines) {
        val header = THREAD.matchEntire(raw)
        val line = raw.trim()
        if (header != null) {
            current = ThreadBlock(header.groupValues[1], raw.startsWith("\"main\" ")).also(blocks::add)
        } else if (line.isEmpty()) {
            current = null
        } else {
            current?.take(line)
        }
    }
    return blocks
}

private fun frameOf(line: String): String =
    when {
        line.length > MAX_FRAME_CHARS -> UNKNOWN
        line.startsWith("at ") -> javaFrame(line)
        else -> nativeFrame(line)
    }

private fun javaFrame(line: String): String {
    val match = JAVA_FRAME.matchEntire(line) ?: return UNKNOWN
    return if (allowedName(match.groupValues[1])) line.removePrefix("at ") else UNKNOWN
}

private fun nativeFrame(line: String): String {
    val path = NATIVE_FRAME.matchEntire(line)?.groupValues?.get(1) ?: return UNKNOWN
    val file = path.substringAfterLast('/')
    val name = file.removeSuffix(".so")
    return if (file.endsWith(".so") && SAFE_LIB.matches(name)) "native $name.so" else UNKNOWN
}

/** A class (with its trailing dot) or a dotted name in an allowed package, or such a package itself. */
private fun allowedName(name: String): Boolean = ALLOWED_PREFIXES.any { name.startsWith(it) || "$name." == it }

private fun readCapped(stream: InputStream): String {
    val out = ByteArrayOutputStream()
    val chunk = ByteArray(CHUNK)
    while (out.size() < TRACE_READ_LIMIT) {
        val n = stream.read(chunk, 0, minOf(CHUNK, TRACE_READ_LIMIT - out.size()))
        if (n < 0) break
        out.write(chunk, 0, n)
    }
    return out.toString(Charsets.UTF_8.name())
}
