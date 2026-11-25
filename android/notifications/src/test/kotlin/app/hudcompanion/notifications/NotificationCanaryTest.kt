// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

import app.hudcompanion.core.settings.SettingKeys
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A synthetic canary in every text field, the package and the Android key goes through every path (send, coalesce,
 * each drop, fail, removal, app off, master off, revocation): no log line holds it, every line is one of the fixed
 * log lines, no value or `toString` of ours holds it, and the settings store is not written with it.
 */
class NotificationCanaryTest {
    private val pkg = "org.canary7f3.app"
    private val long = "org.canary7f3." + "a".repeat(60)
    private val rig = NotificationRig(apps = listOf(pkg, long))

    private fun meta(key: String) = NotificationRig.meta(key = "0|$pkg|7|$CANARY-$key|10001", packageName = pkg)

    private val text =
        PostedText(
            sender = "$CANARY sender",
            title = "$CANARY title",
            conversation = "$CANARY chat",
            subText = "$CANARY sub",
            latest = "$CANARY latest 482913",
            bigText = "$CANARY big",
            text = "$CANARY text",
            appLabel = "$CANARY app",
            postTimeMs = 1_790_000_000_000L,
        )

    private fun everyPath() {
        rig.post(meta("a"), text)
        rig.post(meta("b"), text)
        rig.post(meta("b"), text.copy(latest = "$CANARY newer"))
        rig.post(meta("c").copy(summary = true), text)
        rig.post(meta("d").copy(ongoing = true), text)
        rig.post(meta("e").copy(localOnly = true), text)
        rig.post(meta("f").copy(secret = true), text)
        rig.post(meta("g").copy(packageName = "org.example.off"), text)
        rig.post(meta("l").copy(packageName = long), text)
        rig.queue.released(meta("a").key, "ack_timeout")
        rig.queue.released(meta("b").key, "$CANARY reason")
        rig.intake.removed(meta("b").key)
        rig.store.set(SettingKeys.NOTIFICATION_QUEUE_MAX, 1)
        rig.post(meta("h"), text)
        rig.post(meta("i"), text)
        rig.post(meta("j"), text)
    }

    @Test
    fun `no log line holds the canary and every line is a fixed log line`() {
        everyPath()
        rig.store.set(SettingKeys.NOTIFICATIONS_ENABLED, false)
        rig.post(meta("k"), text)
        rig.intake.revoked()
        assertTrue(rig.lines.size >= 12, "${rig.lines.size} lines")
        val bad = rig.lines.filterNot { line -> LINES.any { it.matches(line) } }
        assertEquals(emptyList<String>(), bad)
        assertFalse(rig.lines.any { it.contains(CANARY, ignoreCase = true) }, "a log line holds the canary")
        assertEquals(
            setOf("summary", "ongoing", "local_only", "secret", "app_off", "package_too_long", "queue_full")
                .plus("master_off"),
            rig.lines
                .filter { it.startsWith("notif drop") }
                .map { it.substringAfter("reason=") }
                .toSet(),
        )
    }

    @Test
    fun `the settings store is never written with a notification field, only the wipe on revocation`() {
        val before = rig.storage.values.toMap()
        everyPath()
        val after = rig.storage.values.toMap() - SettingKeys.NOTIFICATION_QUEUE_MAX.name
        assertEquals(before, after)
        rig.intake.revoked()
        assertEquals("", rig.storage.values[SettingKeys.NOTIFICATION_APPS.name])
        assertFalse(
            rig.storage.values.values
                .any { it.contains(CANARY, ignoreCase = true) },
        )
    }

    @Test
    fun `no toString of ours holds a field, the key or the package`() {
        everyPath()
        val values = rig.sink.sent + listOf(text, meta("x"))
        assertTrue(rig.sink.sent.isNotEmpty())
        for (value in values) assertFalse(value.toString().contains("canary", ignoreCase = true), value.toString())
        assertTrue(
            rig.sink.sent
                .first()
                .message
                .contains(CANARY),
            "the item itself lost its text",
        )
        assertFalse(
            rig.sink.sent
                .first()
                .message
                .contains("482913"),
            "the code was not masked",
        )
    }
}

private const val CANARY = "CANARY7f3"

private val LINES =
    listOf(
        Regex("notif drop reason=($DROPS)"),
        Regex("notif coalesced msg_id=[0-9]+"),
        Regex("notif send msg_id=[0-9]+ bytes=[0-9]+ masked=[0-9]+"),
        Regex("notif sent msg_id=[0-9]+"),
        Regex("notif fail msg_id=[0-9]+ reason=($FAILURES)"),
    )

private const val FAILURES = "ack_timeout|needs_reconnect|write_rejected|gate_deny|status_[0-9]+|other"

private const val DROPS = "master_off|app_off|package_too_long|summary|own|ongoing|local_only|secret|queue_full"
