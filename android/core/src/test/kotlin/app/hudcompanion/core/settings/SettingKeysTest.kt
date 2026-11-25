// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The default of `voice.filler_languages`: the four languages he speaks. */
private val fillerDefault = listOf("ru", "uk", "en", "fr")
private val vadNames = listOf("silero", "open_pct", "close_pct", "min_speech_ms", "pre_roll_ms", "hangover_ms")

class SettingKeysTest {
    /** One key, the value a user could set that is not the default, and the canonical text of both. */
    private class Row<T>(
        val key: SettingKey<T>,
        val defaults: Pair<T, String>,
        val others: Pair<T, String>,
    )

    private val rows: List<Row<*>> =
        listOf(
            Row(SettingKeys.AUTO_OFF_S, 10 to "10", 0 to "0"),
            Row(SettingKeys.CLOCK_24H, Clock24h.SYSTEM to "system", Clock24h.OFF to "false"),
            Row(SettingKeys.UNITS_METRIC, true to "true", false to "false"),
            Row(SettingKeys.WIDGETS_ENABLED, true to "true", false to "false"),
            Row(SettingKeys.DASHBOARD_LAYOUT, "thirds" to "thirds", "thirds" to "thirds"),
            Row(SettingKeys.FACE_SIDE, FaceSide.LEFT to "left", FaceSide.RIGHT to "right"),
            Row(SettingKeys.FACE_PACK, "dotmatrix" to "dotmatrix", "user.my-face" to "user.my-face"),
            Row(SettingKeys.DASHBOARD_CARDS, listOf("todo") to "todo", listOf("notes", "todo") to "notes,todo"),
            Row(SettingKeys.TALK_AFTER_ANSWER, AfterAnswer.LISTEN to "listen", AfterAnswer.PRESS to "press"),
            Row(SettingKeys.TALK_FOLLOW_UP_S, 8 to "8", 15 to "15"),
            Row(SettingKeys.BRIGHTNESS, 50 to "50", 80 to "80"),
            Row(SettingKeys.BRIGHTNESS_AUTO, true to "true", false to "false"),
            Row(SettingKeys.HUD_PAUSED, false to "false", true to "true"),
            Row(SettingKeys.WIDGET_EXPERIMENT, true to "true", false to "false"),
            Row(SettingKeys.GLASSES_REPLY_PAGE, false to "false", true to "true"),
            Row(SettingKeys.WIDGET_EMPTY_MODE, WidgetEmptyMode.HIDE to "hide", WidgetEmptyMode.NO_TASKS to "no_tasks"),
            Row(SettingKeys.VOICE_KEY_WAIT_MS, 10_000 to "10000", 2_500 to "2500"),
            Row(SettingKeys.VOICE_CONTINUE_AFTER_REPLY, true to "true", false to "false"),
            Row(SettingKeys.VOICE_REPLY_HOLD_S, 8 to "8", 30 to "30"),
            Row(SettingKeys.VOICE_FOLLOW_UP_SILENCE_S, 20 to "20", 0 to "0"),
            Row(SettingKeys.VOICE_PHRASE_MIN_WORDS, 2 to "2", 0 to "0"),
            Row(SettingKeys.VOICE_PHRASE_MIN_CHARS, 2 to "2", 1 to "1"),
            Row(SettingKeys.VOICE_STT_KEEPALIVE_MS, 10_000 to "10000", 5_000 to "5000"),
            Row(SettingKeys.VOICE_STT_PING_MS, 5_000 to "5000", 0 to "0"),
            Row(SettingKeys.VOICE_STT_RETRIES, 3 to "3", 0 to "0"),
            Row(SettingKeys.VOICE_STT_RETRY_BACKOFF_MS, 500 to "500", 1_000 to "1000"),
            Row(SettingKeys.VOICE_STT_RENEW_LIMIT, 0 to "0", 5 to "5"),
            Row(SettingKeys.VOICE_DICTATION_SILENCE_S, 0 to "0", 30 to "30"),
            Row(SettingKeys.VOICE_VAD_SILERO, true to "true", false to "false"),
            Row(SettingKeys.VOICE_VAD_OPEN_PCT, 50 to "50", 70 to "70"),
            Row(SettingKeys.VOICE_VAD_CLOSE_PCT, 35 to "35", 20 to "20"),
            Row(SettingKeys.VOICE_VAD_MIN_SPEECH_MS, 250 to "250", 0 to "0"),
            Row(SettingKeys.VOICE_VAD_PRE_ROLL_MS, 800 to "800", 500 to "500"),
            Row(SettingKeys.VOICE_VAD_HANGOVER_MS, 600 to "600", 1_200 to "1200"),
            Row(
                SettingKeys.VOICE_FOLLOW_UP_REARM,
                FollowUpRearm.AFTER_COMPLETE to "after_complete",
                FollowUpRearm.ON_WORDS to "on_words",
            ),
            Row(SettingKeys.VOICE_FOLLOW_UP_REARM_DELAY_MS, 0 to "0", 1_500 to "1500"),
            Row(SettingKeys.LINK_NATIVE_AI_PAGE_BEAT, true to "true", false to "false"),
            Row(SettingKeys.VOICE_FILTER_FILLERS, true to "true", false to "false"),
            Row(SettingKeys.VOICE_FILLER_LANGUAGES, fillerDefault to "ru,uk,en,fr", listOf("fr") to "fr"),
            Row(SettingKeys.VOICE_FILLER_LANGUAGES_ROSTER, listOf("-") to "-", listOf("ru", "sv") to "ru,sv"),
            Row(SettingKeys.BRIGHTNESS_MAX, 100 to "100", 50 to "50"),
            Row(SettingKeys.LINK_CONNECTING_LIMIT_S, 40 to "40", 0 to "0"),
            Row(SettingKeys.LINK_KEEPALIVE_WAKE, true to "true", false to "false"),
            Row(SettingKeys.LINK_RETRY_MAX_S, 10 to "10", 30 to "30"),
            Row(SettingKeys.LINK_WAITING_AFTER_S, 600 to "600", 0 to "0"),
            Row(SettingKeys.APP_ICON_BADGE, false to "false", true to "true"),
            Row(SettingKeys.NOTIFICATIONS_ENABLED, false to "false", true to "true"),
            Row(SettingKeys.NOTIFICATION_APPS, emptyList<String>() to "", listOf("org.example.a") to "org.example.a"),
            Row(SettingKeys.NOTIFICATION_AUTO_DISPLAY, false to "false", true to "true"),
            Row(SettingKeys.NOTIFICATION_DND, true to "true", false to "false"),
            Row(SettingKeys.NOTIFICATION_DISPLAY_TIME_S, 5 to "5", 10 to "10"),
            Row(SettingKeys.NOTIFICATION_MASK_CODES, true to "true", false to "false"),
            Row(SettingKeys.NOTIFICATION_INCLUDE_ONGOING, false to "false", true to "true"),
            Row(SettingKeys.NOTIFICATION_QUEUE_MAX, 0 to "0", 50 to "50"),
            Row(SettingKeys.NOTIFICATION_REPLY_SCREEN_CHARS, 150 to "150", 240 to "240"),
            Row(SettingKeys.WEATHER_REFRESH_MINUTES, 30 to "30", 5 to "5"),
            Row(SettingKeys.WEATHER_GLASSES, true to "true", false to "false"),
            Row(SettingKeys.UI_COMPOSER_MAX_LINES, 6 to "6", 0 to "0"),
            Row(SettingKeys.UI_COMPOSER_MAX_SHARE, 50 to "50", 0 to "0"),
            Row(SettingKeys.UI_COMPOSER_EXPAND, true to "true", false to "false"),
        )

    /** The v1 key names of the design (the voice VAD keys from `vadNames`). */
    private val v1Names: Set<String> =
        setOf(
            "display.auto_off_s",
            "display.clock_24h",
            "units.metric",
            "display.widgets_enabled",
            "dashboard.layout",
            "dashboard.face_side",
            "face.pack",
            "dashboard.cards",
            "talk.after_answer",
            "talk.follow_up_s",
            "display.brightness",
            "display.brightness_auto",
            "hud.paused",
            "glasses.widget_experiment",
            "glasses.reply_page",
            "widget.empty_mode",
            "voice.key_wait_ms",
            "voice.continue_after_reply",
            "voice.reply_hold_s",
            "voice.follow_up_silence_s",
            "voice.follow_up_rearm",
            "voice.follow_up_rearm_delay_ms",
            "voice.phrase_min_words",
            "voice.phrase_min_chars",
            "voice.stt_keepalive_ms",
            "voice.stt_ping_ms",
            "voice.stt_retries",
            "voice.stt_retry_backoff_ms",
            "voice.stt_renew_limit",
            "voice.dictation_silence_s",
            "link.native_ai_page_beat",
            "voice.filter_fillers",
            "voice.filler_languages",
            "voice.filler_languages_roster",
            "glasses.brightness_max",
            "link.connecting_limit_s",
            "link.keepalive_wake",
            "link.retry_max_s",
            "link.waiting_after_s",
            "notifications.app_icon_badge",
            "notifications.enabled",
            "notifications.apps",
            "notifications.auto_display",
            "notifications.dnd",
            "notifications.display_time_s",
            "notifications.mask_codes",
            "notifications.include_ongoing",
            "notifications.queue_max",
            "notifications.reply_screen_chars",
            "weather.refresh_minutes",
            "weather.glasses",
            "ui.composer_max_lines",
            "ui.composer_max_share",
            "ui.composer_expand",
        ) + vadNames.map { "voice.vad_$it" }

    @Test
    fun `the key table holds exactly the v1 keys, in the names of the design`() {
        assertEquals(v1Names, SettingKeys.fixed.map { it.name }.toSet())
        assertEquals(v1Names.size, SettingKeys.fixed.size)
        assertEquals(v1Names, rows.map { it.key.name }.toSet())
    }

    @Test
    fun `every key reads its default and the default text`() {
        val rig = Rig()
        rows.forEach { row ->
            assertEquals(row.defaults.first, rig.store.get(row.key), row.key.name)
            assertEquals(row.defaults.second, rig.store.getText(row.key.name), row.key.name)
        }
        assertEquals(emptyList<String>(), rig.log.lines)
        assertTrue(rig.storage.values.isEmpty(), "reading stores nothing")
    }

    @Test
    fun `every key round-trips through the typed and the text API, and survives a restart`() {
        val rig = Rig()
        rows.forEach { row -> rig.store.setText(row.key.name, row.others.second) }
        val restarted = Rig(rig.storage)
        rows.forEach { row ->
            assertEquals(row.others.first, restarted.store.get(row.key), row.key.name)
            assertEquals(row.others.second, restarted.store.getText(row.key.name), row.key.name)
        }
        assertEquals(emptyList<String>(), rig.log.lines + restarted.log.lines)
        val typed = Rig().also { t -> rows.forEach { t.store.setTyped(it) } }
        assertEquals(rig.storage.values, typed.storage.values, "the typed and the text API store the same text")
    }

    private fun <T> SettingsStore.setTyped(row: Row<T>) {
        assertEquals(SetOutcome.STORED, set(row.key, row.others.first), row.key.name)
    }

    @Test
    fun `auto off takes exactly 3, 5, 10, 15, 30, 60 and 0 for never`() {
        val rig = Rig()
        listOf(3, 5, 10, 15, 30, 60, 0).forEach {
            assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.AUTO_OFF_S, it), "$it")
            assertEquals(it, rig.store.get(SettingKeys.AUTO_OFF_S))
        }
        assertEquals(emptyList<String>(), rig.log.lines)
        listOf(1, 4, 20, 61, -1).forEach {
            assertEquals(SetOutcome.CLAMPED, rig.store.set(SettingKeys.AUTO_OFF_S, it), "$it")
            assertEquals(10, rig.store.get(SettingKeys.AUTO_OFF_S), "$it")
        }
    }

    @Test
    fun `the composer keys read 6 lines, 50 percent, expand on, and take every value of the sheets`() {
        val rig = Rig()
        assertEquals(6, rig.store.get(SettingKeys.UI_COMPOSER_MAX_LINES))
        assertEquals(50, rig.store.get(SettingKeys.UI_COMPOSER_MAX_SHARE))
        assertEquals(true, rig.store.get(SettingKeys.UI_COMPOSER_EXPAND))
        listOf(0, 3, 4, 5, 6, 8, 10, 12).forEach {
            assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.UI_COMPOSER_MAX_LINES, it), "lines $it")
            assertEquals(it, Rig(rig.storage).store.get(SettingKeys.UI_COMPOSER_MAX_LINES), "survives a restart: $it")
        }
        listOf(0, 30, 40, 50, 60, 70).forEach {
            assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.UI_COMPOSER_MAX_SHARE, it), "share $it")
        }
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("ui.composer_max_share", "150"))
        assertEquals(100, rig.store.get(SettingKeys.UI_COMPOSER_MAX_SHARE), "a percent never passes 100")
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("ui.composer_max_lines", "-2"))
        assertEquals(0, rig.store.get(SettingKeys.UI_COMPOSER_MAX_LINES), "a negative count reads as no cap")
    }

    @Test
    fun `the filler filter is on by default, off when he turns it off, and a malformed value reads as on`() {
        val rig = Rig()
        assertEquals(true, rig.store.get(SettingKeys.VOICE_FILTER_FILLERS))
        assertEquals("true", rig.store.getText("voice.filter_fillers"))
        assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.VOICE_FILTER_FILLERS, false))
        assertEquals(false, Rig(rig.storage).store.get(SettingKeys.VOICE_FILTER_FILLERS))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("voice.filter_fillers", "maybe"))
        assertEquals(true, rig.store.get(SettingKeys.VOICE_FILTER_FILLERS))
    }

    @Test
    fun `the filler languages are all four by default, any list he stores, and a malformed list reads as all four`() {
        val rig = Rig()
        val all = fillerDefault
        assertEquals(all, rig.store.get(SettingKeys.VOICE_FILLER_LANGUAGES))
        assertEquals("ru,uk,en,fr", rig.store.getText("voice.filler_languages"))
        assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.VOICE_FILLER_LANGUAGES, listOf("en", "fr")))
        assertEquals(listOf("en", "fr"), Rig(rig.storage).store.get(SettingKeys.VOICE_FILLER_LANGUAGES))
        assertEquals(SetOutcome.STORED, rig.store.setText("voice.filler_languages", ""))
        assertEquals(emptyList<String>(), rig.store.get(SettingKeys.VOICE_FILLER_LANGUAGES))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("voice.filler_languages", "ru,Russian"))
        assertEquals(all, rig.store.get(SettingKeys.VOICE_FILLER_LANGUAGES))
    }

    @Test
    fun `the app icon badge is off by default, on when he turns it on, and a malformed value reads as off`() {
        val rig = Rig()
        assertEquals(false, rig.store.get(SettingKeys.APP_ICON_BADGE))
        assertEquals("false", rig.store.getText("notifications.app_icon_badge"))
        assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.APP_ICON_BADGE, true))
        assertEquals(true, Rig(rig.storage).store.get(SettingKeys.APP_ICON_BADGE))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("notifications.app_icon_badge", "maybe"))
        assertEquals(false, rig.store.get(SettingKeys.APP_ICON_BADGE))
    }

    @Test
    fun `the widget empty mode is hide by default, no_tasks when set, and a malformed value reads as hide`() {
        val rig = Rig()
        assertEquals(WidgetEmptyMode.HIDE, rig.store.get(SettingKeys.WIDGET_EMPTY_MODE))
        assertEquals("hide", rig.store.getText("widget.empty_mode"))
        assertEquals(SetOutcome.STORED, rig.store.setText("widget.empty_mode", "no_tasks"))
        assertEquals(WidgetEmptyMode.NO_TASKS, Rig(rig.storage).store.get(SettingKeys.WIDGET_EMPTY_MODE))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("widget.empty_mode", "No tasks"))
        assertEquals(WidgetEmptyMode.HIDE, rig.store.get(SettingKeys.WIDGET_EMPTY_MODE))
    }

    @Test
    fun `notification apps hold package names only, none by default, and display time takes 3, 5 and 10`() {
        val rig = Rig()
        assertEquals(emptyList<String>(), rig.store.get(SettingKeys.NOTIFICATION_APPS))
        val many = (1..60).map { "org.example.app$it" }
        assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.NOTIFICATION_APPS, many))
        assertEquals(many, rig.store.get(SettingKeys.NOTIFICATION_APPS), "a count limit cut the list")
        val bad = rig.store.setText(SettingKeys.NOTIFICATION_APPS.name, "org.example.a,not a pkg")
        assertEquals(SetOutcome.CLAMPED, bad)
        assertEquals(emptyList<String>(), rig.store.get(SettingKeys.NOTIFICATION_APPS))
        listOf(3, 5, 10).forEach {
            assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.NOTIFICATION_DISPLAY_TIME_S, it), "$it")
        }
        assertEquals(SetOutcome.CLAMPED, rig.store.set(SettingKeys.NOTIFICATION_DISPLAY_TIME_S, 7))
        assertEquals(5, rig.store.get(SettingKeys.NOTIFICATION_DISPLAY_TIME_S))
    }

    @Test
    fun `talk follow-up takes 5, 8, 10 and 15 and nothing else`() {
        val (rig, key) = Rig() to SettingKeys.TALK_FOLLOW_UP_S
        listOf(5, 8, 10, 15).forEach { assertEquals(SetOutcome.STORED, rig.store.set(key, it)) }
        assertEquals(SetOutcome.CLAMPED, rig.store.set(key, 9))
        assertEquals(8, rig.store.get(key))
    }

    @Test
    fun `the connecting limit is 40 s by default, 0 turns it off, and a negative value clamps to 0`() {
        val rig = Rig().also { assertEquals(40, it.store.get(SettingKeys.LINK_CONNECTING_LIMIT_S)) }
        listOf(0, 1, 120, Int.MAX_VALUE).forEach {
            assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.LINK_CONNECTING_LIMIT_S, it), "$it")
            assertEquals(it, Rig(rig.storage).store.get(SettingKeys.LINK_CONNECTING_LIMIT_S), "$it")
        }
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("link.connecting_limit_s", "-5"))
        assertEquals(0, rig.store.get(SettingKeys.LINK_CONNECTING_LIMIT_S))
    }

    @Test
    fun `the follow-up silence takes 0 as Never and never stores -1 or 3601 as given`() {
        val (rig, key) = Rig() to SettingKeys.VOICE_FOLLOW_UP_SILENCE_S
        val seen = listOf(0, -1, 3_601).map { rig.store.set(key, it) to rig.store.get(key) }
        assertEquals(listOf(SetOutcome.STORED to 0, SetOutcome.CLAMPED to 0, SetOutcome.CLAMPED to 3_600), seen)
    }

    @Test
    fun `the voice key wait is 10000 ms by default, takes any positive value and clamps zero to 1`() {
        val rig = Rig().also { assertEquals(10_000, it.store.get(SettingKeys.VOICE_KEY_WAIT_MS)) }
        listOf(1, 2_500, 60_000, Int.MAX_VALUE).forEach {
            assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.VOICE_KEY_WAIT_MS, it), "$it")
            assertEquals(it, Rig(rig.storage).store.get(SettingKeys.VOICE_KEY_WAIT_MS), "$it")
        }
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("voice.key_wait_ms", "0"))
        assertEquals(1, rig.store.get(SettingKeys.VOICE_KEY_WAIT_MS))
        assertEquals(listOf("settings clamped voice.key_wait_ms"), rig.log.lines)
    }
}
