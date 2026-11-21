// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class ReasonKeyRulesTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun `reason key rows give exactly the expected errors`(
        name: String,
        manifest: ModuleManifest,
        expected: List<ManifestError>,
    ) {
        assertEquals(expected, validate(manifest), name)
    }

    companion object {
        private const val PERMISSION = "android.permission.ACCESS_COARSE_LOCATION"
        private const val CAMERA = "android.permission.CAMERA"
        private const val HOST = "api.example.com"
        private const val READ = "location.rounded"

        private fun missing(
            field: String,
            value: String,
        ): ManifestError = ManifestError(ManifestRule.REASON_MISSING, field, value)

        private fun undeclared(
            field: String,
            value: String,
        ): ManifestError = ManifestError(ManifestRule.REASON_UNDECLARED, field, value)

        private fun case(
            name: String,
            manifest: ModuleManifest,
            vararg errors: ManifestError,
        ): Arguments = Arguments.of(name, manifest, errors.toList())

        @JvmStatic
        fun rows(): List<Arguments> = permissionRows() + hostRows() + readRows() + otherRows()

        private fun permissionRows(): List<Arguments> =
            listOf(
                case("permission with its key", VALID),
                case(
                    "permission without a key",
                    VALID.copy(permissionReasonKeys = emptyMap()),
                    missing("permissionReasonKeys", PERMISSION),
                ),
                case(
                    "permission with a blank key",
                    VALID.copy(permissionReasonKeys = mapOf(PERMISSION to " ")),
                    missing("permissionReasonKeys", PERMISSION),
                ),
                case(
                    "key for a permission that is not declared",
                    VALID.copy(permissionReasonKeys = VALID.permissionReasonKeys + (CAMERA to "k")),
                    undeclared("permissionReasonKeys", CAMERA),
                ),
            )

        private fun hostRows(): List<Arguments> =
            listOf(
                case("host with its key", VALID),
                case("host without a key", VALID.copy(hostReasonKeys = emptyMap()), missing("hostReasonKeys", HOST)),
                case(
                    "host with a blank key",
                    VALID.copy(hostReasonKeys = mapOf(HOST to "")),
                    missing("hostReasonKeys", HOST),
                ),
                case(
                    "key for a host that is not declared",
                    VALID.copy(hostReasonKeys = VALID.hostReasonKeys + ("other.example.org" to "k")),
                    undeclared("hostReasonKeys", "other.example.org"),
                ),
                case(
                    "key for a host but no host declared",
                    VALID.copy(networkHosts = emptyList()),
                    undeclared("hostReasonKeys", HOST),
                ),
            )

        private fun readRows(): List<Arguments> =
            listOf(
                case("read with its key", VALID),
                case(
                    "read without a key",
                    VALID.copy(readReasonKeys = mapOf("clock" to "k")),
                    missing("readReasonKeys", READ),
                ),
                case(
                    "key for a read that is not declared",
                    VALID.copy(readReasonKeys = VALID.readReasonKeys + ("link.state" to "k")),
                    undeclared("readReasonKeys", "link.state"),
                ),
            )

        private fun otherRows(): List<Arguments> =
            listOf(
                case(
                    "a declaration used twice needs one key, and is a duplicate",
                    VALID.copy(permissions = listOf(PERMISSION, PERMISSION)),
                    ManifestError(ManifestRule.LIST_DUPLICATE, "permissions", PERMISSION),
                ),
                case(
                    "nothing declared and no key",
                    VALID.copy(
                        permissions = emptyList(),
                        reads = emptyList(),
                        networkHosts = emptyList(),
                        permissionReasonKeys = emptyMap(),
                        hostReasonKeys = emptyMap(),
                        readReasonKeys = emptyMap(),
                    ),
                ),
            )
    }
}
