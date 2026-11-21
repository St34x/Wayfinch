// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import app.hudcompanion.moduleapi.glance.GlancePort

/** A module of the app: it declares itself in [manifest] and gets everything it may use in [ModuleContext]. */
public interface Module {
    public val manifest: ModuleManifest

    /** Called by the core when the module is switched on (and, if the glasses are connected, at once). */
    public fun start(ctx: ModuleContext)

    /** The core calls this on switch-off, revoke or app stop. Must not throw; the core catches it anyway. */
    public fun stop()
}

/**
 * The only things a module can reach. Each port is limited to what the manifest declares; a call outside it is
 * refused by the implementation. The ports are interfaces here and have no implementation in this module.
 */
public interface ModuleContext {
    public val regions: RegionsPort
    public val input: InputPort
    public val data: DataPort
    public val http: HttpPort
    public val server: ServerPort
    public val settings: SettingsPort
    public val scheduler: SchedulerPort
    public val strings: StringsPort
    public val glances: GlancePort
}
