// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

private const val MAX_EXITS = 16
private const val MAX_TRACED_EXITS = 2
private const val EXIT_DETAIL_BYTES = 8 * 1024
private val SAFE_VERSION = Regex("""[0-9]+\.[0-9]+\.[0-9]+(-[0-9a-f]{8,40})?""")
private val SAFE_MODEL = Regex("""[A-Za-z0-9][A-Za-z0-9 ._-]{0,39}""")

/** T1.450: one drop line: up to 20 `key=value` words of lower-case keys and plain values, nothing else. */
private val SAFE_DROP = Regex("""[a-z_]{1,24}=[A-Za-z0-9_-]{1,24}( [a-z_]{1,24}=[A-Za-z0-9_-]{1,24}){0,19}""")

/** Facts about the app build that go into the bundle. */
internal data class BundleApp(
    val versionName: String,
    val versionCode: Long,
)

/** Facts about the device: model, SDK level, StrongBox. */
internal data class BundleDevice(
    val model: String,
    val sdk: Int,
    val strongBox: Boolean,
)

/**
 * One `ApplicationExitInfo`: its time, reason code and importance, its description (written only through the shape
 * check of [AnrTrace.description]) and, for an ANR, the frames [AnrTrace.reduce] kept of its trace.
 */
internal data class ExitRecord(
    val timeMillis: Long,
    val reason: Int,
    val importance: Int,
    val description: String? = null,
    val frames: List<String> = emptyList(),
)

/** Everything a bundle is made of: the typed facts and nothing else. */
internal data class BundleFacts(
    val app: BundleApp,
    val device: BundleDevice,
    val exits: List<ExitRecord>,
    val events: List<LogEvent>,
    /** T1.450: the glasses drop log lines (DropLog), oldest first; each kept only in its key=value shape. */
    val drops: List<String> = emptyList(),
)

/**
 * The log bundle of the "Export logs" button (T1.246). The bundle is assembled from typed fields only: every line is
 * `key=value` of a fixed key, a number, `yes`/`no`, or a string that matched its allowlist shape (else `?`). Nothing is
 * pattern-stripped from free text: the one system text taken in, an exit description, is written whole or as `?`, and
 * trace frames only in the shapes of [AnrTrace]. A token, a one-time code, an enrolment payload, a key, a certificate
 * or a message cannot reach it.
 */
internal fun buildBundle(
    facts: BundleFacts,
    nowMillis: Long,
): String {
    val (app, device) = facts
    val lines =
        mutableListOf(
            "bundle=1",
            "created=$nowMillis",
            "app.version.name=${app.versionName.takeIf(SAFE_VERSION::matches) ?: "?"}",
            "app.version.code=${app.versionCode}",
            "device.model=${device.model.takeIf(SAFE_MODEL::matches) ?: "?"}",
            "device.sdk=${device.sdk}",
            "device.strongbox=${if (device.strongBox) "yes" else "no"}",
        )
    lines += exitLines(facts.exits.take(MAX_EXITS))
    facts.events.forEachIndexed { i, e -> lines += "event.$i=${e.line()}" }
    facts.drops.forEachIndexed { i, d -> lines += "drop.$i=${d.takeIf(SAFE_DROP::matches) ?: "?"}" }
    return lines.joinToString("\n", postfix = "\n")
}

/**
 * `exit.<i>`, `exit.<i>.desc` and the `exit.<i>.frame.<j>` lines of the 2 newest exits with frames. The desc and frame
 * lines together stay within 8 KiB: frames past that are left out.
 */
private fun exitLines(exits: List<ExitRecord>): List<String> {
    val descs = exits.mapIndexed { i, x -> "exit.$i.desc=${AnrTrace.description(x.description)}" }
    var budget = EXIT_DETAIL_BYTES - descs.sumOf { it.length + 1 }
    val traced = exits.indices.filter { exits[it].frames.isNotEmpty() }.take(MAX_TRACED_EXITS)
    val lines = mutableListOf<String>()
    exits.forEachIndexed { i, x ->
        lines += "exit.$i=${x.timeMillis} ${x.reason} ${x.importance}"
        lines += descs[i]
        val frames = if (i in traced) x.frames else emptyList()
        for ((j, frame) in frames.withIndex()) {
            val line = "exit.$i.frame.$j=${frame.takeIf(AnrTrace::isReduced) ?: "?"}"
            if (line.length + 1 > budget) break
            budget -= line.length + 1
            lines += line
        }
    }
    return lines
}
