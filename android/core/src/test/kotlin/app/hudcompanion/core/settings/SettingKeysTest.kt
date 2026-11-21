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
            Row(SettingKeys.WIDGET_EMPTY_MODE, WidgetEmptyMode.HIDE to "hide", WidgetEmptyMode.NO_TASKS to "no_tasks"),
            Row(SettingKeys.VOICE_KEY_WAIT_MS, 10_000 to "10000", 2_500 to "2500"),
            Row(SettingKeys.VOICE_CONTINUE_AFTER_REPLY, true to "true", false to "false"),
            Row(SettingKeys.VOICE_REPLY_HOLD_S, 8 to "8", 30 to "30"),
            Row(SettingKeys.VOICE_FOLLOW_UP_SILENCE_S, 20 to "20", 0 to "0"),
            Row(SettingKeys.VOICE_PHRASE_MIN_WORDS, 2 to "2", 0 to "0"),
            Row(SettingKeys.VOICE_PHRASE_MIN_CHARS, 2 to "2", 1 to "1"),
            Row(SettingKeys.VOICE_STT_KEEPALIVE_MS, 10_000 to "10000", 5_000 to "5000"),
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
            Row(SettingKeys.WEATHER_REFRESH_MINUTES, 30 to "30", 5 to "5"),
            Row(SettingKeys.WEATHER_GLASSES, true to "true", false to "false"),
        )

    @Test
    fun `the key table holds exactly the v1 keys, in the names of the design`() {
        val names =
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
                "weather.refresh_minutes",
                "weather.glasses",
            ) + vadNames.map { "voice.vad_$it" }
        assertEquals(names, SettingKeys.fixed.map { it.name }.toSet())
        assertEquals(names.size, SettingKeys.fixed.size)
        assertEquals(names, rows.map { it.key.name }.toSet())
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

    @Test
    fun `an out-of-range or malformed value is clamped to the default with exactly one log line`() {
        val cases =
            listOf(
                "display.auto_off_s" to "7",
                "display.auto_off_s" to "ten",
                "dashboard.face_side" to "up",
                "dashboard.layout" to "wide",
                "talk.after_answer" to "always",
                "talk.follow_up_s" to "12",
                "display.clock_24h" to "yes",
                "units.metric" to "1",
                "face.pack" to "Bad Pack",
                "dashboard.cards" to "todo,Not An Id",
                "voice.follow_up_rearm" to "always",
                "voice.follow_up_rearm_delay_ms" to "-1",
            )
        cases.forEach { (name, text) ->
            val rig = Rig()
            val defaultText = rig.store.getText(name)
            assertEquals(SetOutcome.CLAMPED, rig.store.setText(name, text), name)
            assertEquals(listOf("settings clamped $name"), rig.log.lines, name)
            assertEquals(defaultText, rig.store.getText(name), name)
        }
    }

    @Test
    fun `the words he added for a language are empty by default and survive a restart as one key per language`() {
        val rig = Rig()
        val ru = requireNotNull(SettingKeys.fillerWords("ru"))
        val en = requireNotNull(SettingKeys.fillerWords("en"))
        assertEquals("voice.filler_words.ru", ru.name)
        assertEquals(emptyList<String>(), rig.store.get(ru))
        assertEquals("", rig.store.getText("voice.filler_words.ru"))
        assertEquals(SetOutcome.STORED, rig.store.set(ru, listOf("ну", "как бы", "э-э")))
        assertEquals(SetOutcome.STORED, rig.store.setText("voice.filler_words.en", "like,you know"))
        val restarted = Rig(rig.storage)
        assertEquals(listOf("ну", "как бы", "э-э"), restarted.store.get(ru))
        assertEquals(listOf("like", "you know"), restarted.store.get(en))
        assertEquals("ну,как бы,э-э", restarted.store.getText("voice.filler_words.ru"))
        assertEquals(emptyList<String>(), restarted.log.lines + rig.log.lines)
    }

    @Test
    fun `the roster tells absent from emptied, and a stored list keeps the unit mark of a seeded table line`() {
        // I-15b v4 (operator 2026-11-20 ~11:00), T7: an emptied roster survives a restart; absent = the marker
        val rig = Rig()
        val roster = SettingKeys.VOICE_FILLER_LANGUAGES_ROSTER
        assertEquals(listOf(SettingKeys.FILLER_ROSTER_UNSET), rig.store.get(roster))
        assertEquals(SetOutcome.STORED, rig.store.set(roster, emptyList()))
        assertEquals(emptyList<String>(), Rig(rig.storage).store.get(roster))
        val ru = requireNotNull(SettingKeys.fillerWords("ru"))
        assertEquals(SetOutcome.STORED, rig.store.set(ru, listOf("э", "мм @unit")))
        assertEquals(listOf("э", "мм @unit"), Rig(rig.storage).store.get(ru))
        assertEquals(null, SettingKeys.normalFillerWord("мм @unit"), "a word he types is never marked")
    }

    @Test
    fun `a stored list with one bad word reads as empty, and only a language code names a key`() {
        val rig = Rig()
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("voice.filler_words.ru", "ну,Not A Word!"))
        assertEquals(emptyList<String>(), rig.store.get(requireNotNull(SettingKeys.fillerWords("ru"))))
        assertEquals(listOf("settings clamped voice.filler_words.ru"), rig.log.lines)
        assertEquals(null, SettingKeys.fillerWords("Russian"))
        assertEquals(null, SettingKeys.fillerWords(""))
        assertEquals(SetOutcome.REFUSED, rig.store.setText("voice.filler_words.Russian", "ну"))
        assertEquals(SetOutcome.REFUSED, rig.store.setText("voice.filler_words", "ну"))
    }

    @Test
    fun `a filler word is trimmed, lower case and one space between words, or none`() {
        assertEquals("э-э", SettingKeys.normalFillerWord("  Э-Э "))
        assertEquals("как бы", SettingKeys.normalFillerWord("Как   бы"))
        assertEquals("y'know", SettingKeys.normalFillerWord("Y'know"))
        assertEquals("n’est-ce", SettingKeys.normalFillerWord("n’est-ce"))
        assertEquals("a b", SettingKeys.normalFillerWord("a\nb"), "a line break is a space")
        listOf("", "   ", "a,b", "ну!", "x/y", "#ну").forEach {
            assertEquals(null, SettingKeys.normalFillerWord(it), it)
        }
    }

    @Test
    fun `a log line holds the key and never the value`() {
        val rig = Rig()
        rig.store.setText("face.pack", "secret-value with spaces")
        rig.store.setText("not.a.key", "secret-value")
        assertEquals(listOf("settings clamped face.pack", "settings refused"), rig.log.lines)
    }

    @Test
    fun `an unknown key is refused, stored nowhere and read as null`() {
        val rig = Rig()
        val unknown = listOf("display.brightness_max", "foo", "", "display.auto_off_s ", "modules.weather.city")
        (unknown + listOf("face.slots.x", "FACE.P")).forEach { name ->
            assertEquals(SetOutcome.REFUSED, rig.store.setText(name, "1"), name)
            assertEquals(null, rig.store.getText(name), name)
        }
        assertEquals(true to 0, rig.storage.values.isEmpty() to rig.storage.writes)
    }

    @Test
    fun `a stored value that is no longer valid reads as the default and is logged once per text`() {
        val storage = MemStorage(mutableMapOf("display.auto_off_s" to "7", "dashboard.face_side" to "up"))
        val rig = Rig(storage)
        repeat(3) { assertEquals(10, rig.store.get(SettingKeys.AUTO_OFF_S)) }
        assertEquals(FaceSide.LEFT, rig.store.get(SettingKeys.FACE_SIDE))
        assertEquals(listOf("display.auto_off_s", "dashboard.face_side").map { "settings clamped $it" }, rig.log.lines)
        storage.values["display.auto_off_s"] = "8"
        rig.store.get(SettingKeys.AUTO_OFF_S)
        assertEquals(3, rig.log.lines.size, "a new bad text is a new line")
    }

    @Test
    fun `a change is announced once, and an unchanged or default-to-default write is not`() {
        val rig = Rig()
        val seen = mutableListOf<SettingChange>()
        val handle = rig.store.observe { seen += it }
        listOf(10, 30, 30).forEach { rig.store.set(SettingKeys.AUTO_OFF_S, it) }
        rig.store.setText("dashboard.face_side", "right")
        val heard = seen.map { it.name to it.text }
        assertEquals(listOf("display.auto_off_s" to "30", "dashboard.face_side" to "right"), heard)
        assertEquals(2, rig.storage.writes)
        handle.close()
        rig.store.set(SettingKeys.AUTO_OFF_S, 60)
        assertEquals(2, seen.size, "a closed observer hears nothing")
    }

    @Test
    fun `a clamped write is announced with the clamped value that was stored`() {
        val rig = Rig().also { it.store.set(SettingKeys.AUTO_OFF_S, 30) }
        val seen = mutableListOf<SettingChange>().also { list -> rig.store.observe { list += it } }
        rig.store.setText("display.auto_off_s", "7")
        assertEquals(listOf(SettingChange("display.auto_off_s", "10")), seen)
        assertEquals(10, rig.store.get(SettingKeys.AUTO_OFF_S))
    }

    @Test
    fun `repairing an invalid stored text with the value it already reads as is no change`() {
        val rig = Rig(MemStorage(mutableMapOf("display.auto_off_s" to "7")))
        val seen = mutableListOf<SettingChange>().also { list -> rig.store.observe { list += it } }
        assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.AUTO_OFF_S, 10))
        assertEquals("10", rig.storage.values["display.auto_off_s"], "the invalid text is replaced")
        assertEquals(emptyList<SettingChange>(), seen)
    }

    @Test
    fun `dashboard cards keep at most three distinct ids in order, and an empty list is a real value`() {
        val rig = Rig()
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("dashboard.cards", "a-card,b-card,c-card,d-card"))
        assertEquals(listOf("a-card", "b-card", "c-card"), rig.store.get(SettingKeys.DASHBOARD_CARDS))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("dashboard.cards", "a-card,a-card"))
        assertEquals(listOf("a-card"), rig.store.get(SettingKeys.DASHBOARD_CARDS))
        assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.DASHBOARD_CARDS, emptyList()))
        assertEquals(emptyList<String>(), Rig(rig.storage).store.get(SettingKeys.DASHBOARD_CARDS))
    }

    @Test
    fun `face slots are a map of at most four entries per pack id`() {
        val rig = Rig()
        val key = checkNotNull(SettingKeys.faceSlots("dotmatrix"))
        assertEquals("face.slots.dotmatrix", key.name)
        assertEquals(emptyMap<String, String>(), rig.store.get(key))
        val slots = mapOf("w2" to "none", "w1" to "battery.glasses")
        assertEquals(SetOutcome.STORED, rig.store.set(key, slots))
        assertEquals("w1=battery.glasses,w2=none", rig.store.getText("face.slots.dotmatrix"))
        assertEquals(slots, Rig(rig.storage).store.get(key))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText(key.name, "a=none,b=none,c=none,d=none,e=none"))
        assertEquals(4, rig.store.get(key).size)
        assertEquals(SetOutcome.CLAMPED, rig.store.setText(key.name, "w1=none,w1=battery"))
        assertEquals(emptyMap<String, String>(), rig.store.get(key))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText(key.name, "w1"))
    }

    @Test
    fun `face slots are keyed by a pack id, user packs included, and nothing else`() {
        assertEquals("face.slots.user.my-face", SettingKeys.faceSlots("user.my-face")?.name)
        val bad = listOf("", "ab", "My Face", "user.", "a/b", "x".repeat(33))
        bad.forEach { assertEquals(null, SettingKeys.faceSlots(it), it) }
        assertEquals(SetOutcome.REFUSED, Rig().store.setText("face.slots.", "w1=none"))
    }
}
