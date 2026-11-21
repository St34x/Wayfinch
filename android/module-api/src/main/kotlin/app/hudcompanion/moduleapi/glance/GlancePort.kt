// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.glance

import app.hudcompanion.moduleapi.ModuleManifest

/** What publishing a glance kind that the manifest does not declare raises. */
public class GlanceRefusedException(
    public val kind: String,
) : RuntimeException("glance refused: $kind")

/**
 * Where a module puts its glance values. The implementation (the compositor's glance hub, T1.303a) refuses a kind
 * the manifest does not declare with [GlanceRefusedException] ([declaresGlance] is the check), and coalesces: the
 * newest value wins, no faster than the spec's `minIntervalS`.
 */
public interface GlancePort {
    /** Sets the value of [kind]; null means no value now, and the slot shows its empty form. */
    public fun publish(
        kind: String,
        value: GlanceValue?,
    )
}

/** True when [kind] is one of the glances this manifest declares: the only kinds a module may publish. */
public fun declaresGlance(
    manifest: ModuleManifest,
    kind: String,
): Boolean = manifest.glances.any { it.kind == kind }
