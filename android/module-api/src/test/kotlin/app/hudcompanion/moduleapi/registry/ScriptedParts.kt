// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import app.hudcompanion.moduleapi.HttpResponse
import app.hudcompanion.moduleapi.Module
import app.hudcompanion.moduleapi.ModuleContext
import app.hudcompanion.moduleapi.ModuleManifest
import app.hudcompanion.moduleapi.RevocableHttpPort
import app.hudcompanion.moduleapi.fake.FakeHttpPort
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** A module whose start and stop run the test's own code (it may call back into the registry or throw). */
internal class ScriptedModule(
    override val manifest: ModuleManifest,
    private val onStart: (ModuleContext) -> Unit = {},
    private val onStop: () -> Unit = {},
) : Module {
    var starts = 0
    var stops = 0

    override fun start(ctx: ModuleContext) {
        starts++
        onStart(ctx)
    }

    override fun stop() {
        stops++
        onStop()
    }
}

/** A module whose manifest cannot be read. */
internal class UnreadableManifestModule : Module {
    override val manifest: ModuleManifest get() = error("manifest unreadable")

    override fun start(ctx: ModuleContext) = Unit

    override fun stop() = Unit
}

/** One ordered log that the ports and the modules of a test all write to (safe across threads). */
internal class EventLog {
    private val lines: MutableList<String> = Collections.synchronizedList(mutableListOf())

    fun add(line: String) {
        lines += line
    }

    fun all(): List<String> = synchronized(lines) { lines.toList() }
}

/** The core HTTP port with a log: [refuseAll] is written to [log] before it does anything else. */
internal class LoggingHttp(
    private val log: EventLog,
    allowed: List<String> = listOf("api.example.com"),
) : RevocableHttpPort {
    val inner = FakeHttpPort(allowed, mutableListOf()) { _, _ -> HttpResponse(200, "") }
    private val cuts = AtomicInteger()
    val refuseAllCalls: Int get() = cuts.get()
    var failRefuseAll = false

    override fun refuseAll() {
        log.add("refuseAll")
        cuts.incrementAndGet()
        check(!failRefuseAll) { "refuseAll failed" }
        inner.refuseAll()
    }

    override fun get(
        host: String,
        path: String,
    ): HttpResponse = inner.get(host, path)
}
