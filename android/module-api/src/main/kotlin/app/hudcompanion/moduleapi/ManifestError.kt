// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

/**
 * The rule a manifest broke. One value per rule, so a test (or the phone) can tell a missing key from a bad host. The
 * one exception is the attribution link: [ATTRIBUTION_URL_REFUSED] covers every reason, as there is one field.
 */
public enum class ManifestRule {
    ID_FORMAT,
    ID_NOT_NEUTRAL,
    VERSION_NOT_SEMVER,
    REGION_SYSTEM,
    INPUT_RESERVED,
    HOST_WILDCARD,
    HOST_SCHEME,
    HOST_PORT,
    HOST_PATH,
    HOST_IP_LITERAL,
    HOST_TRAILING_DOT,
    HOST_EMPTY_LABEL,
    HOST_FORMAT,
    HOST_NOT_PUBLIC,
    READ_UNKNOWN,
    REFRESH_TOO_FAST,
    REFRESH_MISSING,
    REFRESH_ON_EVENT,
    REFRESH_NOT_POSITIVE,
    REASON_MISSING,
    REASON_UNDECLARED,
    ATTRIBUTION_URL_REFUSED,
    REQUIRES_SELF,
    REQUIRES_DUPLICATE,
    SKILL_FORMAT,
    SKILL_RESERVED,
    SERVER_COUNTERPART_MISMATCH,
    FIELD_BLANK,
    FIELD_TOO_LONG,
    LIST_DUPLICATE,
    GLANCE_KIND_FORMAT,
    GLANCE_KIND_NAMESPACE,
    GLANCE_KIND_DUPLICATE,
    GLANCE_INTERVAL_TOO_FAST,
    GLANCE_BELOW_REFRESH,
    GLANCE_BATTERY_CLASS,
}

/** One broken rule: the manifest [field] it concerns and the offending [value] (a name, a host, a number). */
public data class ManifestError(
    public val rule: ManifestRule,
    public val field: String,
    public val value: String,
)
