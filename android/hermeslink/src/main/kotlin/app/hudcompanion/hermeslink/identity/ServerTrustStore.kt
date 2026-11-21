// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import java.util.Base64

private const val MAX_PINS = 8
private const val PIN_PREFIX = "sha256/"
private const val SEPARATOR = '\n'
private const val PIN_BASE64 = 44
private const val PIN_BYTES = 32

/**
 * `sha256/` and 44 base64 characters that decode to 32 bytes and encode back to the same text (the enrolment rule,
 * so no non-zero pad bits; OkHttp's pinner checks no length).
 */
private fun isSha256Pin(pin: String): Boolean {
    val text = pin.removePrefix(PIN_PREFIX)
    if (!pin.startsWith(PIN_PREFIX) || text.length != PIN_BASE64) return false
    return try {
        val bytes = Base64.getDecoder().decode(text)
        bytes.size == PIN_BYTES && Base64.getEncoder().encodeToString(bytes) == text
    } catch (ignored: IllegalArgumentException) {
        false
    }
}

/** What [ServerTrustStore.load] found. A trusted record always has 1 to 8 pins; there is no unpinned state. */
public sealed interface TrustLoad {
    /** The enrolment [origin] and its pins (`sha256/<base64>` of 32 bytes in canonical form, distinct). */
    public class Trusted(
        public val origin: String,
        pins: List<String>,
    ) : TrustLoad {
        public val pins: List<String> = pins.toList()

        init {
            require(origin.isNotEmpty() && SEPARATOR !in origin) { "bad origin" }
            require(this.pins.size in 1..MAX_PINS && this.pins.distinct().size == this.pins.size) { "bad pin count" }
            require(this.pins.all(::isSha256Pin)) { "bad pin" }
        }

        override fun toString(): String = "Trusted(origin=$origin, pins=${pins.size})"
    }

    public data object Missing : TrustLoad

    /** The file exists but does not open or does not hold a valid record: the link must not connect. */
    public data object Unreadable : TrustLoad
}

/** The server the phone enrolled with: its origin and pins, replaced only by a new successful enrolment. */
public class ServerTrustStore internal constructor(
    private val file: SealedFile,
    private val log: IdentityLog,
) {
    /** Returns false when the record could not be written. */
    public fun save(trusted: TrustLoad.Trusted): Boolean {
        val lines = listOf(trusted.origin) + trusted.pins
        return file.write(lines.joinToString(SEPARATOR.toString()).toByteArray(Charsets.UTF_8))
    }

    public fun load(): TrustLoad =
        when (val read = file.read()) {
            FileRead.Absent -> TrustLoad.Missing
            FileRead.Damaged -> TrustLoad.Unreadable
            is FileRead.Opened -> parse(read.bytes.toString(Charsets.UTF_8).split(SEPARATOR))
        }

    /**
     * Deletes the record file and its key (T1.371: a revocation erases the whole identity, so a revoked phone is
     * not enrolled); false when either is still there. A second call is a no-op.
     */
    public fun wipe(): Boolean = file.wipe()

    /** A record [TrustLoad.Trusted] refuses (a pin that is not [isSha256Pin], too many pins, ...) is unreadable. */
    private fun parse(lines: List<String>): TrustLoad =
        try {
            TrustLoad.Trusted(lines.first(), lines.drop(1))
        } catch (e: IllegalArgumentException) {
            log.line("trust load invalid error=${typeName(e)}")
            TrustLoad.Unreadable
        }
}
