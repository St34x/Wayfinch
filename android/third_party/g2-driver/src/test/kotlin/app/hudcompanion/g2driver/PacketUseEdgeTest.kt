// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * More spellings for the shadow and characteristic rules of [PacketUses], beside [PacketUseRulesTest]: each planted
 * text is `G2.kt` with one more declaration or one more line, fed to [G2Structure.violations]; none may pass.
 */
class PacketUseEdgeTest {
    private val source = G2Structure.source
    private val getter = ": IntRange get() = 0 until size"

    private fun survivors(planted: Map<String, String>): List<String> =
        planted.filterValues { G2Structure.violations(it).isEmpty() }.keys.toList()

    private fun withDeclaration(declaration: String): String = "$source\n$declaration\n"

    private fun afterWrite(
        notify: Boolean,
        line: String,
    ): String {
        val indent = " ".repeat(if (notify) NOTIFY_INDENT else FILE_INDENT)
        val write = "\n${indent}targetChar.value = packet\n"
        return source.replace(write, "$write$indent$line\n")
    }

    @Test
    fun `an indices extension with a nullable, bounded, function-typed, annotated or fun form is caught`() {
        val planted =
            mapOf(
                "nullable receiver" to withDeclaration("internal val <T> List<T>?.indices$getter"),
                "bounded type parameter" to withDeclaration("internal val <T : Any> List<T>.indices$getter"),
                "function type receiver" to withDeclaration("internal val ((Int) -> Unit).indices$getter"),
                "annotated" to withDeclaration("@Suppress(\"x\") internal val <T> List<T>.indices$getter"),
                "fun form" to withDeclaration("internal fun <T> List<T>.indices(): IntRange = 0 until size"),
                "backtick name" to withDeclaration("internal val <T> List<T>.`indices`$getter"),
                "package-qualified" to withDeclaration("internal val <T> kotlin.collections.List<T>.indices$getter"),
                "var form" to withDeclaration("internal var <T> List<T>.indices$getter"),
            )
        assertEquals(emptyList<String>(), survivors(planted), "planted shadows that pass")
        assertEquals(emptyList<String>(), G2Structure.violations(source), "the unchanged module")
    }

    @Test
    fun `a change through another spelling of a write characteristic is caught in both loops`() {
        val indent = " ".repeat(NOTIFY_INDENT)
        val write = "\n${indent}targetChar.value = packet\n"
        val planted =
            mapOf(
                "this-qualified" to afterWrite(notify = true, "this.rightWriteChar!!.value.fill(8)"),
                "labelled this" to afterWrite(notify = false, "this@" + "G2.rightFileWriteChar?.value?.fill(8)"),
                "notify characteristic" to afterWrite(notify = true, "rightNotifyChar?.value?.fill(8)"),
                "left characteristic" to afterWrite(notify = true, "leftWriteChar?.value?.fill(8)"),
                "reassigned field" to afterWrite(notify = false, "rightFileWriteChar = null"),
                "continued write line" to source.replace(write, "$write$indent    ?.also { it.fill(8) }\n"),
            )
        assertEquals(emptyList<String>(), survivors(planted), "planted characteristic changes that pass")
    }

    private companion object {
        const val FILE_INDENT = 16
        const val NOTIFY_INDENT = 20
    }
}
