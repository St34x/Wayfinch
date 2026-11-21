// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.fake

import app.hudcompanion.moduleapi.HttpResponse
import app.hudcompanion.moduleapi.Module
import app.hudcompanion.moduleapi.ModuleContext
import app.hudcompanion.moduleapi.ModuleManifest

/**
 * The host of a module test: a fake of every [ModuleContext] port, each limited to what [manifest] declares, each
 * recording its calls in [calls] (one line per call, refused calls too). [http] answers through [resolver] (200 and an
 * empty body by default) and only for the manifest `networkHosts`.
 */
public class FakeModuleHost(
    public val manifest: ModuleManifest,
    resolver: (host: String, path: String) -> HttpResponse = { _, _ -> HttpResponse(OK, "") },
) {
    private val log = mutableListOf<String>()

    public val calls: List<String> get() = log.toList()
    public val regions: FakeRegionsPort = FakeRegionsPort(manifest.regions, log)
    public val input: FakeInputPort = FakeInputPort(manifest.input, log)
    public val data: FakeDataPort = FakeDataPort(manifest.reads, log)
    public val http: FakeHttpPort = FakeHttpPort(manifest.networkHosts, log, resolver)
    public val server: FakeServerPort = FakeServerPort(manifest.serverCounterpart, log)
    public val settings: FakeSettingsPort = FakeSettingsPort(log)
    public val scheduler: FakeSchedulerPort = FakeSchedulerPort(log)
    public val strings: FakeStringsPort = FakeStringsPort(log)
    public val glances: FakeGlancePort = FakeGlancePort(manifest, log)

    /** The context to hand to [Module.start]. */
    public val context: ModuleContext =
        object : ModuleContext {
            override val regions = this@FakeModuleHost.regions
            override val input = this@FakeModuleHost.input
            override val data = this@FakeModuleHost.data
            override val http = this@FakeModuleHost.http
            override val server = this@FakeModuleHost.server
            override val settings = this@FakeModuleHost.settings
            override val scheduler = this@FakeModuleHost.scheduler
            override val strings = this@FakeModuleHost.strings
            override val glances = this@FakeModuleHost.glances
        }

    private companion object {
        const val OK = 200
    }
}
