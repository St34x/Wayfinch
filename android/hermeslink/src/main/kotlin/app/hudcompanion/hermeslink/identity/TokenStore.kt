// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

/** The device token for the link. [toString] never shows the value. */
public class Token(
    public val value: String,
) {
    init {
        require(value.isNotEmpty()) { "empty token" }
    }

    override fun toString(): String = "Token(redacted)"
}

/** What [TokenStore.load] found. */
public sealed interface TokenLoad {
    public class Present(
        public val token: Token,
    ) : TokenLoad

    public data object Missing : TokenLoad

    /** The file exists but does not open (damaged, or its key is gone): treat as no token. */
    public data object Unreadable : TokenLoad
}

/** The device token at rest, sealed under its own Keystore key. [wipe] is the body of revocation step 3. */
public class TokenStore internal constructor(
    private val file: SealedFile,
) {
    /** Returns false when the token could not be written; the caller treats that as a failed enrolment. */
    public fun save(token: Token): Boolean = file.write(token.value.toByteArray(Charsets.UTF_8))

    public fun load(): TokenLoad =
        when (val read = file.read()) {
            FileRead.Absent -> TokenLoad.Missing
            FileRead.Damaged -> TokenLoad.Unreadable
            is FileRead.Opened -> present(read.bytes)
        }

    private fun present(bytes: ByteArray): TokenLoad =
        when {
            bytes.isEmpty() -> TokenLoad.Unreadable
            else -> TokenLoad.Present(Token(bytes.toString(Charsets.UTF_8)))
        }

    /** Deletes the token file and its key alias; false when either is still there. A second call is a no-op. */
    public fun wipe(): Boolean = file.wipe()
}
