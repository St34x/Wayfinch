// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.params.provider.Arguments

/** A manifest that passes every rule and uses each optional field once; a test row changes one thing in it. */
internal val VALID: ModuleManifest =
    ModuleManifest(
        id = "weather",
        version = "1.0.0",
        nameKey = "module_weather_name",
        summaryKey = "module_weather_summary",
        iconKey = "icon_weather",
        category = "information",
        permissions = listOf("android.permission.ACCESS_COARSE_LOCATION"),
        reads = listOf(BrokerIds.LOCATION_ROUNDED, BrokerIds.CLOCK),
        networkHosts = listOf("api.example.com"),
        regions = listOf(Region.FACE),
        input = listOf("tap"),
        batteryClass = BatteryClass.PERIODIC,
        refreshS = 3600,
        requires = listOf("clock"),
        permissionReasonKeys = mapOf("android.permission.ACCESS_COARSE_LOCATION" to "reason_location"),
        hostReasonKeys = mapOf("api.example.com" to "reason_host_weather"),
        readReasonKeys =
            mapOf(
                BrokerIds.LOCATION_ROUNDED to "reason_read_location",
                BrokerIds.CLOCK to "reason_read_clock",
            ),
        privacyNoteKey = "privacy_weather",
        attributionKey = "attribution_weather",
        attributionUrl = "https://example.com/credit",
        homeCard = HomeCard.STATUS,
    )

/** [VALID] with one host and its reason key, so a host row triggers only the host rules. */
internal fun withHost(host: String): ModuleManifest =
    VALID.copy(networkHosts = listOf(host), hostReasonKeys = mapOf(host to "reason_host"))

/** [VALID] with these reads and a reason key for each, so a read row triggers only the read rule. */
internal fun withReads(vararg reads: String): ModuleManifest =
    VALID.copy(reads = reads.toList(), readReasonKeys = reads.associateWith { "reason_read" })

/** One table row: a name for the report, the manifest and the rules it must break (any order). */
internal fun row(
    name: String,
    manifest: ModuleManifest,
    vararg rules: ManifestRule,
): Arguments = Arguments.of(name, manifest, rules.toList())

internal fun ruleSet(manifest: ModuleManifest): List<ManifestRule> = validate(manifest).map { it.rule }.sorted()
