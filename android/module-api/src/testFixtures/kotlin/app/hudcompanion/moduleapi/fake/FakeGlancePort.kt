// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.fake

import app.hudcompanion.moduleapi.ModuleManifest
import app.hudcompanion.moduleapi.glance.GlancePort
import app.hudcompanion.moduleapi.glance.GlanceRefusedException
import app.hudcompanion.moduleapi.glance.GlanceValue
import app.hudcompanion.moduleapi.glance.declaresGlance

/** Keeps the newest value per kind; a kind the manifest does not declare is refused as the real port refuses it. */
public class FakeGlancePort(
    private val manifest: ModuleManifest,
    private val calls: MutableList<String>,
) : GlancePort {
    private val latest = linkedMapOf<String, GlanceValue?>()

    public val values: Map<String, GlanceValue?> get() = latest.toMap()

    override fun publish(
        kind: String,
        value: GlanceValue?,
    ) {
        calls += "glances.publish $kind"
        if (!declaresGlance(manifest, kind)) throw GlanceRefusedException(kind)
        latest[kind] = value
    }
}
