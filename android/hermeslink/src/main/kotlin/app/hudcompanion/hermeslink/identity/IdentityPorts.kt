// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

/** Where a Keystore key lives, read from its `KeyInfo` (an unknown secure level counts as [UNKNOWN]). */
public enum class KeyLevel { STRONGBOX, TEE, SOFTWARE, UNKNOWN }

/** Decides whether a fresh enrolment key is good enough. Tests on a software-only emulator inject their own. */
public fun interface KeyLevelPolicy {
    public fun accepts(level: KeyLevel): Boolean

    public companion object {
        /** The shipped policy: StrongBox or TEE, never software and never an unknown level. */
        public val HARDWARE: KeyLevelPolicy = KeyLevelPolicy { it == KeyLevel.STRONGBOX || it == KeyLevel.TEE }
    }
}

/** Log port of the identity package. Lines carry types, levels and codes, never a token, code, SPKI, PEM or pin. */
public fun interface IdentityLog {
    public fun line(text: String)
}

/** The type name for a log line: the simple name, or the full name when it is empty (an anonymous or local class). */
internal fun typeName(e: Throwable): String = e.javaClass.simpleName.ifEmpty { e.javaClass.name }
