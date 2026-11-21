// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.HttpPort
import app.hudcompanion.moduleapi.HttpResponse
import app.hudcompanion.moduleapi.Module
import app.hudcompanion.moduleapi.ModuleContext
import app.hudcompanion.moduleapi.ModuleManifest
import app.hudcompanion.moduleapi.RevocableHttpPort
import app.hudcompanion.moduleapi.fake.FakeHttpPort
import app.hudcompanion.moduleapi.fake.FakeModuleHost

/** A manifest with no permission and no host (PQ5: on at once). */
internal fun plain(id: String): ModuleManifest =
    ModuleManifest(
        id = id,
        version = "1.0.0",
        nameKey = "module_${id}_name",
        summaryKey = "module_${id}_summary",
        iconKey = "icon_$id",
        category = "information",
    )

/** [plain] plus [hosts], each with its reason key. */
internal fun withHosts(
    id: String,
    vararg hosts: String,
): ModuleManifest = plain(id).copy(networkHosts = hosts.toList(), hostReasonKeys = hosts.associateWith { "r" })

/** [plain] plus one permission and its reason key. */
internal fun withPermission(
    id: String,
    permission: String,
): ModuleManifest = plain(id).copy(permissions = listOf(permission), permissionReasonKeys = mapOf(permission to "r"))

/** A module that counts its starts and stops and keeps every context it got. */
internal class CountingModule(
    override val manifest: ModuleManifest,
    private val failStart: Boolean = false,
    private val failStop: Boolean = false,
) : Module {
    var starts = 0
    var stops = 0
    val contexts = mutableListOf<ModuleContext>()

    override fun start(ctx: ModuleContext) {
        starts++
        contexts += ctx
        check(!failStart) { "start failed" }
    }

    override fun stop() {
        stops++
        check(!failStop) { "stop failed" }
    }
}

/** A consent value the [FakeConsent] issued for one request. */
internal data class FakeToken(
    val request: ConsentRequest,
) : ConsentToken

/** Grants a token only for the request it was issued for; [verifies] counts every check. */
internal class FakeConsent : ConsentPort {
    var verifies = 0
    var onVerify: () -> Unit = {}

    override fun verify(
        request: ConsentRequest,
        token: ConsentToken,
    ): Boolean {
        verifies++
        onVerify()
        return token is FakeToken && token.request == request
    }
}

/** The core's HTTP port: [FakeHttpPort] plus a refuseAll counter and one open connection that refuseAll closes. */
internal class CountingHttp(
    allowed: List<String>,
) : RevocableHttpPort {
    val calls = mutableListOf<String>()
    val inner = FakeHttpPort(allowed, calls) { _, _ -> HttpResponse(200, "") }
    var refuseAllCalls = 0
    var openConnection = true
    var failRefuseAll = false

    override fun refuseAll() {
        refuseAllCalls++
        check(!failRefuseAll) { "refuseAll failed" }
        inner.refuseAll()
        openConnection = false
    }

    override fun get(
        host: String,
        path: String,
    ): HttpResponse = inner.get(host, path)
}

/**
 * The glasses session of a test (in place of `FakeGlasses`, T1.21): it records its own connect events and tells the
 * registry. The registry has no way to connect, reconnect or restart anything, so [connects] counts only the test's.
 */
internal class FakeSession(
    private val registry: ModuleRegistry,
) {
    var connects = 0
    var disconnects = 0

    fun connect() {
        connects++
        registry.onConnected()
    }

    fun disconnect() {
        disconnects++
        registry.onDisconnected()
    }
}

/** A registry over fakes; [httpSeen] keeps the HTTP port each started module got. */
internal class RegistryRig(
    allowed: List<String> = listOf("api.example.com"),
) {
    val http = CountingHttp(allowed)
    val consent = FakeConsent()
    val httpSeen = mutableListOf<HttpPort>()
    val manifestsSeen = mutableListOf<ModuleManifest>()
    val registry =
        ModuleRegistry(http, consent) { manifest, port ->
            httpSeen += port
            manifestsSeen += manifest
            val base = FakeModuleHost(manifest).context
            object : ModuleContext by base {
                override val http: HttpPort = port
            }
        }
    val session = FakeSession(registry)

    fun add(manifest: ModuleManifest): CountingModule =
        CountingModule(manifest).also { check(registry.register(it) is Change.Applied) }

    fun state(id: String): ModuleState? = registry.status(id)?.state

    /** Enables [id], which must ask, and grants the consent the fake issues for that request. */
    fun enableWithConsent(id: String): Change {
        val ask = registry.enable(id)
        check(ask is Change.NeedsConsent) { "expected NeedsConsent, got $ask" }
        return registry.grantConsent(id, FakeToken(ask.request))
    }
}
