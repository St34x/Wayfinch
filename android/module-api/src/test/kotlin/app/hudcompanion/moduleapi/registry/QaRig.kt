// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.HttpPort
import app.hudcompanion.moduleapi.ModuleContext
import app.hudcompanion.moduleapi.ModuleManifest
import app.hudcompanion.moduleapi.fake.FakeModuleHost

/** [withHosts] plus the one location permission and its reason key. */
internal fun withPermissionAndHosts(
    id: String,
    vararg hosts: String,
): ModuleManifest =
    withHosts(id, *hosts).copy(
        permissions = listOf("android.permission.ACCESS_COARSE_LOCATION"),
        permissionReasonKeys = mapOf("android.permission.ACCESS_COARSE_LOCATION" to "r"),
    )

/** A registry over a logging HTTP port, the given consent [port] and plain fake contexts. */
internal fun registryOver(port: ConsentPort): ModuleRegistry =
    ModuleRegistry(LoggingHttp(EventLog()), port) { manifest, _ -> FakeModuleHost(manifest).context }

/** A registry over [LoggingHttp] and [FakeConsent] for the QA tests; modules are [ScriptedModule]s. */
internal class QaRig(
    allowed: List<String> = listOf("api.example.com"),
) {
    val log = EventLog()
    val http = LoggingHttp(log, allowed)
    val consent = FakeConsent()
    val manifestsSeen = mutableListOf<ModuleManifest>()
    val contextsSeen = mutableListOf<ModuleContext>()
    val registry =
        ModuleRegistry(http, consent) { manifest, port ->
            manifestsSeen += manifest
            val base = FakeModuleHost(manifest).context
            object : ModuleContext by base {
                override val http: HttpPort = port
            }.also { contextsSeen += it }
        }

    fun add(
        manifest: ModuleManifest,
        onStart: (ModuleContext) -> Unit = {},
        onStop: () -> Unit = {},
    ): ScriptedModule =
        ScriptedModule(manifest, onStart, onStop).also {
            val result = registry.register(it)
            check(result is Change.Applied) { "register refused: $result" }
        }

    fun state(id: String): ModuleState? = registry.status(id)?.state

    /** Enables [id], which must ask, and gives the consent the fake issues for exactly that request. */
    fun enableWithConsent(id: String): Change {
        val ask = registry.enable(id)
        check(ask is Change.NeedsConsent) { "expected NeedsConsent, got $ask" }
        return registry.grantConsent(id, FakeToken(ask.request))
    }
}
