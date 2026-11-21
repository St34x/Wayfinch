// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.docs

import app.hudcompanion.moduleapi.Module
import app.hudcompanion.moduleapi.ModuleManifest
import java.io.File
import java.util.ServiceLoader
import kotlin.system.exitProcess

private const val USAGE = "usage: (--write | --check) <docs/modules.md> [--modules <id>,<id>]"
private const val FAILED = 1
private const val BAD_INPUT = 2
private const val ARGS_WITH_MODULES = 4

/** The manifests of the [Module] classes on the classpath that are registered as `java.util.ServiceLoader` services. */
public fun installedManifests(): List<ModuleManifest> = ServiceLoader.load(Module::class.java).map { it.manifest }

/**
 * The ids in [expectedIds] (the folders `android/modules/<id>/` with a build script) that have no manifest in
 * [manifests]: their rows would be missing from the page, so a generator or a freshness test must not go on.
 */
public fun unregisteredModules(
    expectedIds: List<String>,
    manifests: List<ModuleManifest>,
): List<String> = expectedIds - manifests.map { it.id }.toSet()

private class Request(
    val write: Boolean,
    val file: File,
    val moduleIds: List<String>,
)

private fun parse(args: List<String>): Request? {
    val write = args.firstOrNull() == "--write"
    val withModules = args.size == ARGS_WITH_MODULES && args[2] == "--modules"
    val valid = (write || args.firstOrNull() == "--check") && (args.size == 2 || withModules)
    val ids = if (withModules) args.last().split(",").filter { it.isNotEmpty() } else emptyList()
    return if (valid) Request(write, File(args[1]), ids) else null
}

private fun finish(
    request: Request,
    text: String,
    err: (String) -> Unit,
): Int {
    if (request.write) {
        request.file.writeText(text)
        return 0
    }
    val fresh = request.file.isFile && request.file.readText() == text
    if (!fresh) err("${request.file} is stale or missing: run :module-api:generateModulesDoc and commit the result")
    return if (fresh) 0 else FAILED
}

/**
 * The generator: `--write <file>` writes the page, `--check <file>` compares it with the file. Exit 0 done or fresh, 1
 * stale or missing, 2 bad arguments, duplicate module ids, or an expected module (`--modules`) that registered nothing.
 */
public fun runModulesDoc(
    args: List<String>,
    err: (String) -> Unit,
): Int {
    val request = parse(args)
    val manifests = installedManifests()
    val missing = request?.let { unregisteredModules(it.moduleIds, manifests) }.orEmpty()
    val twice = manifests.groupBy { it.id }.filterValues { it.size > 1 }.keys
    val problem =
        when {
            request == null -> USAGE
            missing.isNotEmpty() -> "modules without a registered Module service: ${missing.joinToString()}"
            twice.isNotEmpty() -> "module ids registered twice: ${twice.joinToString()}"
            else -> null
        }
    return if (request == null || problem != null) {
        err(problem.orEmpty())
        BAD_INPUT
    } else {
        finish(request, renderModulesDoc(manifests), err)
    }
}

public fun main(args: Array<String>) {
    exitProcess(runModulesDoc(args.toList()) { System.err.println(it) })
}
