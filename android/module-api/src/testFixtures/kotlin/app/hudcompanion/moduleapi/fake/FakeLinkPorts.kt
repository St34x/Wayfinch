// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.fake

import app.hudcompanion.moduleapi.SchedulerPort
import app.hudcompanion.moduleapi.ServerPort
import app.hudcompanion.moduleapi.SettingsPort
import app.hudcompanion.moduleapi.StringsPort

/** Messages to the server counterpart; without a `serverCounterpart` in the manifest every use is refused. */
public class FakeServerPort(
    private val counterpart: String?,
    private val calls: MutableList<String>,
) : ServerPort {
    private val outbox = mutableListOf<String>()
    private var handler: ((String) -> Unit)? = null

    public val sent: List<String> get() = outbox.toList()

    override fun send(message: String) {
        calls += "server.send"
        refuseWithoutCounterpart()
        outbox += message
    }

    override fun onMessage(handler: (String) -> Unit) {
        calls += "server.onMessage"
        refuseWithoutCounterpart()
        this.handler = handler
    }

    /** Plays a message from the server; false when the module registered no handler. */
    public fun deliver(message: String): Boolean {
        refuseWithoutCounterpart()
        val target = handler ?: return false
        target(message)
        return true
    }

    private fun refuseWithoutCounterpart() {
        if (counterpart == null) throw UndeclaredUseException("server", "serverCounterpart")
    }
}

/** The module's settings namespace as a map. */
public class FakeSettingsPort(
    private val calls: MutableList<String>,
    public val values: MutableMap<String, String> = mutableMapOf(),
) : SettingsPort {
    override fun get(key: String): String? {
        calls += "settings.get $key"
        return values[key]
    }

    override fun set(
        key: String,
        value: String,
    ) {
        calls += "settings.set $key"
        values[key] = value
    }
}

/** Keeps the ticks; [fire] runs each of them once, as the timer would. */
public class FakeSchedulerPort(
    private val calls: MutableList<String>,
) : SchedulerPort {
    private val ticks = mutableListOf<() -> Unit>()

    override fun schedule(tick: () -> Unit) {
        calls += "scheduler.schedule"
        ticks += tick
    }

    public fun fire() {
        ticks.toList().forEach { it() }
    }
}

/** A string catalog; a key the test did not set answers with the key itself, so a missing string is visible. */
public class FakeStringsPort(
    private val calls: MutableList<String>,
    public val catalog: MutableMap<String, String> = mutableMapOf(),
) : StringsPort {
    override fun get(key: String): String {
        calls += "strings.get $key"
        return catalog[key] ?: key
    }
}
