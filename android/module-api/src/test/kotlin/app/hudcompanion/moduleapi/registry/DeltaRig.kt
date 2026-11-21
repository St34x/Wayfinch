// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.HostRefusedException
import app.hudcompanion.moduleapi.HttpPort
import app.hudcompanion.moduleapi.HttpResponse
import app.hudcompanion.moduleapi.ModuleContext
import app.hudcompanion.moduleapi.ModuleManifest
import app.hudcompanion.moduleapi.RevocableHttpPort
import app.hudcompanion.moduleapi.fake.FakeModuleHost
import java.util.concurrent.atomic.AtomicInteger

/** A registry over [DeltaHttp]; modules are [ScriptedModule]s. */
internal class DeltaRig {
    val http = DeltaHttp()
    val consent = FakeConsent()
    val registry =
        ModuleRegistry(http, consent) { manifest, port ->
            val base = FakeModuleHost(manifest).context
            object : ModuleContext by base {
                override val http: HttpPort = port
            }
        }

    fun add(
        manifest: ModuleManifest,
        onStart: (ModuleContext) -> Unit = {},
        onStop: () -> Unit = {},
    ): ScriptedModule =
        ScriptedModule(manifest, onStart, onStop).also { check(registry.register(it) is Change.Applied) }

    fun state(id: String): ModuleState? = registry.status(id)?.state

    /** The distinct states of all modules. */
    fun states(): List<ModuleState> = registry.statuses.map { it.state }.distinct()

    /** Enables the modules [ids] (none declares anything) and opens the session: they all run. */
    fun runAll(vararg ids: String) {
        ids.forEach { check(registry.enable(it) is Change.Applied) }
        registry.onConnected()
    }

    fun enableWithConsent(id: String): Change {
        val ask = registry.enable(id)
        check(ask is Change.NeedsConsent) { "expected NeedsConsent, got $ask" }
        return registry.grantConsent(id, FakeToken(ask.request))
    }
}

/** A core HTTP port whose [refuseAll] counts, can block ([onCut]) and can fail ([failures] times). */
internal class DeltaHttp : RevocableHttpPort {
    val calls = AtomicInteger()
    val inside = AtomicInteger()
    val maxInside = AtomicInteger()
    val failures = AtomicInteger()
    val sent = AtomicInteger()

    @Volatile
    var refusing = false

    @Volatile
    var onCut: (Int) -> Unit = {}

    override fun refuseAll() {
        val n = calls.incrementAndGet()
        maxInside.accumulateAndGet(inside.incrementAndGet()) { x, y -> maxOf(x, y) }
        try {
            onCut(n)
            check(failures.getAndUpdate { if (it > 0) it - 1 else 0 } <= 0) { "refuseAll failed #$n" }
            refusing = true
        } finally {
            inside.decrementAndGet()
        }
    }

    override fun get(
        host: String,
        path: String,
    ): HttpResponse {
        if (refusing || host != "api.example.com") throw HostRefusedException(host)
        sent.incrementAndGet()
        return HttpResponse(200, "")
    }
}
