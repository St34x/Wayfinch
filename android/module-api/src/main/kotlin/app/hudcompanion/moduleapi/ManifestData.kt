// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

/** Inputs the core owns: a module never lists one, because the core routes them before any module sees them. */
public enum class ReservedInput(
    public val wire: String,
) {
    CARD_ANSWER("card-answer"),
    PUSH_TO_TALK("push-to-talk"),
    STOP("stop"),
}

/** The ids of the data the core broker serves; a manifest `reads` entry must be one of them. */
public object BrokerIds {
    public const val CLOCK: String = "clock"
    public const val BATTERY_GLASSES: String = "battery.glasses"
    public const val BATTERY_PHONE: String = "battery.phone"
    public const val NOTIFICATIONS_COUNT: String = "notifications.count"
    public const val LOCATION_ROUNDED: String = "location.rounded"
    public const val LINK_STATE: String = "link.state"

    public val ALL: Set<String> =
        setOf(CLOCK, BATTERY_GLASSES, BATTERY_PHONE, NOTIFICATIONS_COUNT, LOCATION_ROUNDED, LINK_STATE)
}

/** Skill namespaces the core owns (they drive the registry and the consent flow). */
internal val RESERVED_SKILLS: Set<String> = setOf("config", "module")

/**
 * Last labels of host names that stay on the phone or a private network: refused as a `networkHosts` entry. A list,
 * not a shape: it needs upkeep when a new reserved suffix appears.
 */
internal val NON_PUBLIC_LAST_LABELS: Set<String> =
    setOf("localhost", "local", "localdomain", "internal", "lan", "home", "corp", "arpa")

/**
 * Names of other companies and products that no module id may spell: any run of adjacent parts of the id (split at
 * `-`, `_`, `.` or a space, in any case) joined without a separator equals one of them. Data only; the tree-wide name
 * guard stays the binding check.
 */
internal val NEUTRAL_ID_DENYLIST: Set<String> =
    setOf(
        "even",
        "evenrealities",
        "mentra",
        "mentraos",
        "hermes",
        "nous",
        "nousresearch",
        "claude",
        "anthropic",
        "openai",
        "chatgpt",
        "gemini",
        "alexa",
        "siri",
    )
