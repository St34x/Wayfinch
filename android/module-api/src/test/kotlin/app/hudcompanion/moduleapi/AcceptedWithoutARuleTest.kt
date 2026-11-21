// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * Pins what the rules deliberately or accidentally do NOT refuse today (QA observations O-1 to O-9 of the T1.155a
 * report). Each row is a manifest with no rule broken. If a later task adds a rule for one of them, the row is the
 * place that must change with it; the row name says which behaviour is meant.
 */
class AcceptedWithoutARuleTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `the manifest has no error`(
        name: String,
        manifest: ModuleManifest,
    ) {
        assertEquals(emptyList<ManifestError>(), validate(manifest), name)
    }

    companion object {
        private fun accepted(
            name: String,
            manifest: ModuleManifest,
        ): Arguments = Arguments.of(name, manifest)

        private fun host(name: String): Arguments =
            accepted("O-1 host '$name' (a name; its address is the HTTP adapter's check)", withHost(name))

        private fun input(value: String): Arguments =
            accepted("O-3 input '${visible(value)}' (no format rule)", VALID.copy(input = listOf(value)))

        @JvmStatic
        fun rows(): List<Arguments> = listOf(hostRows(), inputRows(), identityRows(), fieldRows()).flatten()

        private fun hostRows(): List<Arguments> = listOf(host("127.0.0.1.example.com"))

        private fun inputRows(): List<Arguments> =
            listOf(
                input(""),
                input(" "),
                input("push_to_talk"),
                input("pushtotalk"),
                input("card.answer"),
                input("stop\u200B"),
                input("\u0441top"),
            )

        private fun identityRows(): List<Arguments> =
            listOf(
                accepted("O-4 id claude3 (digits make a new part)", VALID.copy(id = "claude3")),
                accepted("O-4 id even2 (digits make a new part)", VALID.copy(id = "even2")),
                accepted("O-6 id with a trailing hyphen", VALID.copy(id = "weather-")),
            )

        private fun fieldRows(): List<Arguments> {
            val blankKey = VALID.copy(permissions = listOf(""), permissionReasonKeys = mapOf("" to "k"))
            val zeroWidth = VALID.copy(hostReasonKeys = mapOf("api.example.com" to "\u200B"))
            return listOf(
                accepted("O-7 refreshS of Int.MAX_VALUE", VALID.copy(refreshS = Int.MAX_VALUE)),
                accepted("O-9 requires entries that are no valid id", VALID.copy(requires = listOf("", "Clock", " x"))),
                accepted("O-9 empty permission with a key", blankKey),
                accepted("O-9 zero-width space as the reason text", zeroWidth),
            )
        }
    }
}
