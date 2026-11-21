// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.374 R1-5: the start on app open comes from the visible activity only, never from a broadcast, a service or
 * another app. `LinkStartOnOpen.onVisible` is called only inside an activity's `onResume`, `startIfWished` only by
 * `LinkStartOnOpen`, no source declares a `BroadcastReceiver` (T1.346: but the boot / update receiver, whose rules are
 * in `BootRestartRulesTest`; `BootRestart` is the other caller of `startIfWished`), and `LinkStartOnOpen` never writes
 * the wish. A source rule with planted negatives; the device rows are in `LinkStartOnOpenInstrumentedTest`.
 */
private const val ALARM_RECEIVER = "NextAlarmReceiver.kt"

/** LINK-STABLE: the receiver of the link's wake-up timers (keep-alive, reconnect waits); it starts nothing. */
private const val LINK_TIMERS = "LinkTimers.kt"

class LinkStartOnOpenRulesTest {
    private val roots = listOf("main", "debug", "release").map { File(androidRoot, "app/src/$it") }

    private fun sources(): Map<String, String> =
        roots
            .flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
            .associate { it.name to it.readText() }

    private val onResume = Regex("""override fun onResume\(\)\s*\{[^}]*LinkStartOnOpen\.onVisible\(this\)""")

    private val startCallers = setOf("LinkStartOnOpen.kt", "LinkService.kt", "BootRestart.kt")

    private fun problems(files: Map<String, String>): List<String> =
        buildList {
            files.forEach { (name, text) ->
                if ("onVisible(" in text && name != "LinkStartOnOpen.kt") {
                    val inResume = ": Activity()" in text && onResume.containsMatchIn(text)
                    if (!inResume) add("$name: onVisible outside onResume")
                }
                if ("startIfWished(" in text && name !in startCallers) {
                    add("$name: startIfWished")
                }
                // T1.346: the one receiver is the boot / update receiver (its own rules: BootRestartRulesTest)
                if (otherReceiver(name, text)) add("$name: BroadcastReceiver")
            }
            if (Regex("""\bwanted\s*=""").containsMatchIn(files["LinkStartOnOpen.kt"].orEmpty())) {
                add("LinkStartOnOpen.kt writes the wish")
            }
        }

    private fun otherReceiver(
        name: String,
        text: String,
    ): Boolean =
        name !in setOf("BootRestartReceiver.kt", ALARM_RECEIVER, PHONE_STATE_RECEIVER, LINK_TIMERS) &&
            Regex("""\bBroadcastReceiver\b""").containsMatchIn(text)

    /**
     * LINK-STABLE: the link-timer receiver is registered at run time, not exported, for our package's own action; its
     * alarm intent names our package and is immutable and one-shot; it names nothing of the link start.
     */
    private fun linkTimerProblems(files: Map<String, String>): List<String> {
        val text = files[LINK_TIMERS] ?: return emptyList()
        val wanted =
            listOf(
                "Context.RECEIVER_NOT_EXPORTED",
                ".setPackage(app.packageName)",
                "PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT",
                "app.packageName + \".glasses.LINK_TIMER\"",
            )
        val banned = listOf("LinkStartOnOpen", "startIfWished", "onVisible", "wanted", "FLAG_MUTABLE")
        return wanted.filterNot { it in text }.map { "$LINK_TIMERS: missing $it" } +
            banned.filter { it in text }.map { "$LINK_TIMERS: names $it" }
    }

    @Test
    fun `the link-timer receiver is runtime, not exported, our own immutable intent, and starts nothing`() {
        val files = sources()
        assertTrue(files.containsKey(LINK_TIMERS), "the receiver moved: vacuous rule")
        assertEquals(emptyList<String>(), linkTimerProblems(files))
        val text = files.getValue(LINK_TIMERS)
        val plants =
            listOf(
                text.replace("Context.RECEIVER_NOT_EXPORTED", "Context.RECEIVER_EXPORTED"),
                text.replace(".setPackage(app.packageName)", ""),
                text.replace("PendingIntent.FLAG_IMMUTABLE or", "PendingIntent.FLAG_MUTABLE or"),
                text.replace("runCatching { run() }", "runCatching { LinkService.startIfWished(context) }"),
            )
        plants.forEachIndexed { i, planted ->
            assertTrue(planted != text, "plant $i found no anchor")
            assertTrue(linkTimerProblems(files + (LINK_TIMERS to planted)).isNotEmpty(), "plant $i passed")
        }
    }

    /**
     * T1.264b: the next-alarm receiver of the to-do module is the second allowed receiver: registered at run time,
     * not exported, for the next-alarm change only, and it names nothing of the link.
     */
    private fun alarmReceiverProblems(files: Map<String, String>): List<String> {
        val text = files[ALARM_RECEIVER] ?: return emptyList()
        val wanted = listOf("Context.RECEIVER_NOT_EXPORTED", "IntentFilter(ALARM_CHANGED)")
        val banned = listOf("LinkService", "LinkStartOnOpen", "startIfWished", "onVisible", "wanted")
        return wanted.filterNot { it in text }.map { "$ALARM_RECEIVER: missing $it" } +
            banned.filter { it in text }.map { "$ALARM_RECEIVER: names $it" }
    }

    @Test
    fun `the next-alarm receiver is runtime, not exported, and names nothing of the link`() {
        val files = sources()
        assertTrue(files.containsKey(ALARM_RECEIVER), "the receiver moved: vacuous rule")
        assertEquals(emptyList<String>(), alarmReceiverProblems(files))
        val text = files.getValue(ALARM_RECEIVER)
        val plants =
            listOf(
                text.replace("Context.RECEIVER_NOT_EXPORTED", "Context.RECEIVER_EXPORTED"),
                text.replace("if (intent.action == ALARM_CHANGED) onChanged()", "LinkService.startIfWished(context)"),
            )
        plants.forEachIndexed { i, planted ->
            assertTrue(planted != text, "plant $i found no anchor")
            assertTrue(alarmReceiverProblems(files + (ALARM_RECEIVER to planted)).isNotEmpty(), "plant $i passed")
        }
    }

    @Test
    fun `only the visible screen's onResume starts the link on open`() {
        val files = sources()
        assertTrue(onResume.containsMatchIn(files.getValue("PrototypeActivity.kt")), "the hook moved: vacuous rule")
        assertTrue(
            onResume.containsMatchIn(files.getValue("ShellActivity.kt")),
            "T1.383a: the shell Home lost the hook",
        )
        assertEquals(emptyList<String>(), problems(files))
    }

    @Test
    fun `planted receiver, service call, onCreate call and a wish write fail the rule`() {
        val files = sources()
        val open = files.getValue("LinkStartOnOpen.kt")
        val onCreate = "class Shown : Activity() { override fun onCreate() { LinkStartOnOpen.onVisible(this) } }"
        val writes = open.replace("!wish.wanted ->", "!wish.wanted.also { wish.wanted = true } ->")
        val plants =
            listOf(
                files + ("BootStart.kt" to "class BootStart : BroadcastReceiver() { fun x(c: Context) {} }"),
                files + ("Other.kt" to "fun go(c: Context) = LinkService.startIfWished(c)"),
                files + ("Shown.kt" to onCreate),
                files + ("LinkStartOnOpen.kt" to writes),
            )
        assertTrue(writes != open, "the wish-write plant found no anchor")
        plants.forEachIndexed { i, planted -> assertTrue(problems(planted).isNotEmpty(), "plant $i passed") }
    }
}
