// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import app.hudcompanion.moduleapi.glance.GlanceSpec
import app.hudcompanion.moduleapi.widget.WidgetSpec

/**
 * Which role a module draws in, never which side of the screen: the compositor maps [FACE] to the face zones and
 * [MAIN] to the main zones of the active placement. [SYSTEM] belongs to the core: a manifest that declares it is
 * refused.
 */
public enum class Region { FACE, MAIN, FULL, SYSTEM }

/** How often a module wants the radio, the CPU or the microphone; the core scheduler enforces it. */
public enum class BatteryClass {
    /** No timer: the module reacts to events only; `refreshS` must be null. */
    EVENT,

    /** Refreshes on a timer, at most once per `refreshS` seconds (at least [MIN_PERIODIC_REFRESH_S]). */
    PERIODIC,

    /** Sub-minute updates while the module is shown; `refreshS`, when given, is above 0. */
    ACTIVE,

    /** Microphone or continuous network use; explicit start and a visible indicator; `refreshS` as for [ACTIVE]. */
    STREAMING,
}

/** The kind of card a module puts on the phone's Home screen. */
public enum class HomeCard { NONE, STATUS, CONTROL }

/** Smallest `refreshS` of a [BatteryClass.PERIODIC] module. */
public const val MIN_PERIODIC_REFRESH_S: Int = 60

/**
 * Everything a module declares about itself. The core reads it to decide what the module may do (permissions,
 * broker data, hosts, regions, inputs), what the phone shows about it (the `*Key` fields are string-resource keys)
 * and when it may run. [validate] checks a manifest; nothing else interprets the fields.
 *
 * A `*ReasonKeys` map goes from each declared permission, host or read to the string key of its plain-language
 * reason. [attributionKey] and [attributionUrl] carry a required credit and its link, when a data source asks for one.
 * The lists are the module's own `List` instances: the registry (T1.155c) keeps a copy of what it validated.
 * [glances] are the small face-slot values the module may publish; none by default, which grants nothing. [widget] is
 * the card and full-page surface (T1.269a); null by default: only a module that declares it may register a widget.
 */
public data class ModuleManifest(
    public val id: String,
    public val version: String,
    public val nameKey: String,
    public val summaryKey: String,
    public val iconKey: String,
    public val category: String,
    public val permissions: List<String> = emptyList(),
    public val reads: List<String> = emptyList(),
    public val networkHosts: List<String> = emptyList(),
    public val regions: List<Region> = emptyList(),
    public val input: List<String> = emptyList(),
    public val batteryClass: BatteryClass = BatteryClass.EVENT,
    public val refreshS: Int? = null,
    public val skills: List<String> = emptyList(),
    public val settingsSchema: String? = null,
    public val requires: List<String> = emptyList(),
    public val serverCounterpart: String? = null,
    public val permissionReasonKeys: Map<String, String> = emptyMap(),
    public val hostReasonKeys: Map<String, String> = emptyMap(),
    public val readReasonKeys: Map<String, String> = emptyMap(),
    public val privacyNoteKey: String? = null,
    public val attributionKey: String? = null,
    public val attributionUrl: String? = null,
    public val homeCard: HomeCard = HomeCard.NONE,
    public val glances: List<GlanceSpec> = emptyList(),
    public val widget: WidgetSpec? = null,
)
