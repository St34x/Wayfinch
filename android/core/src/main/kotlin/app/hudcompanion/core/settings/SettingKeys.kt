// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

private val packId = Regex("(user\\.)?[a-z0-9-]{3,32}")
private val moduleId = Regex("[a-z][a-z0-9-]{1,31}")
private val slotId = Regex("[a-z0-9]{1,8}")
private val glanceKind = Regex("none|[a-z][a-z0-9.-]{0,31}")
private val languageCode = Regex("[a-z]{2,3}")

/** An Android package name: two or more `[A-Za-z][A-Za-z0-9_]*` segments joined by dots. */
private val packageName = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

private val fillerLanguage = Regex("[a-z]{2,3}")
private val fillerWord = Regex("[\\p{L}\\p{N}'’-]+( [\\p{L}\\p{N}'’-]+)*")

/** A stored list entry: a filler word, optionally with the ` @unit` mark a shipped table line carries (I-15b, v4). */
private val storedFillerWord = Regex(fillerWord.pattern + "( @unit)?")
private val whitespace = Regex("\\s+")

private const val MAX_SLOTS = 4
private const val MAX_CARDS = 3

/**
 * The keys of settings version 1 and their defaults (`design/dashboard.md` section 7 and
 * `design/watchfaces-and-layouts.md` section 7.3). A value outside the allowed ones reads and stores as the default;
 * the store logs that once. Skills, frames and voice have no way to write these keys: nothing here is wired to them.
 */
@Suppress("MagicNumber") // the numbers are the data of the key table
public object SettingKeys {
    /** `display.auto_off_s`: seconds until the display goes off; 0 is never. */
    public val AUTO_OFF_S: SettingKey<Int> =
        SettingKey("display.auto_off_s", IntChoiceCodec(listOf(3, 5, 10, 15, 30, 60, 0), 10))
    public val CLOCK_24H: SettingKey<Clock24h> =
        SettingKey(
            "display.clock_24h",
            ChoiceCodec(
                mapOf("system" to Clock24h.SYSTEM, "true" to Clock24h.ON, "false" to Clock24h.OFF),
                Clock24h.SYSTEM,
            ),
        )
    public val UNITS_METRIC: SettingKey<Boolean> = SettingKey("units.metric", BoolCodec(true))
    public val WIDGETS_ENABLED: SettingKey<Boolean> = SettingKey("display.widgets_enabled", BoolCodec(true))

    /** `dashboard.layout`: a built-in layout id (only `thirds` today). */
    public val DASHBOARD_LAYOUT: SettingKey<String> =
        SettingKey("dashboard.layout", ChoiceCodec(mapOf("thirds" to "thirds"), "thirds"))
    public val FACE_SIDE: SettingKey<FaceSide> =
        SettingKey(
            "dashboard.face_side",
            ChoiceCodec(mapOf("left" to FaceSide.LEFT, "right" to FaceSide.RIGHT), FaceSide.LEFT),
        )

    /** `face.pack`: a built-in pack id, or `user.<id>` for an imported one. */
    public val FACE_PACK: SettingKey<String> = SettingKey("face.pack", TextCodec(packId, "dotmatrix"))

    /** `dashboard.cards`: the card widgets in order, at most three module ids. */
    public val DASHBOARD_CARDS: SettingKey<List<String>> =
        SettingKey("dashboard.cards", IdListCodec(moduleId, MAX_CARDS, listOf("todo")))
    public val TALK_AFTER_ANSWER: SettingKey<AfterAnswer> =
        SettingKey(
            "talk.after_answer",
            ChoiceCodec(mapOf("listen" to AfterAnswer.LISTEN, "press" to AfterAnswer.PRESS), AfterAnswer.LISTEN),
        )
    public val TALK_FOLLOW_UP_S: SettingKey<Int> =
        SettingKey("talk.follow_up_s", IntChoiceCodec(listOf(5, 8, 10, 15), 8))

    /** `display.brightness`: the glasses brightness level 1..100 (T1.419); outside it clamps to the nearer end. */
    public val BRIGHTNESS: SettingKey<Int> = SettingKey("display.brightness", IntRangeCodec(1..100, 50))

    /** `display.brightness_auto`: whether the glasses set their brightness themselves (T1.419). */
    public val BRIGHTNESS_AUTO: SettingKey<Boolean> = SettingKey("display.brightness_auto", BoolCodec(true))

    /** `hud.paused`: whether the HUD is paused, set from the Home quick row (T1.419). */
    public val HUD_PAUSED: SettingKey<Boolean> = SettingKey("hud.paused", BoolCodec(false))

    /**
     * `glasses.widget_experiment` (T1.457, spec widget-v1): on every connect the app hides the vendor cards on the
     * right of the vendor dashboard and shows one entry of ours there; OFF sends nothing of it. No phone UI.
     */
    public val WIDGET_EXPERIMENT: SettingKey<Boolean> = SettingKey("glasses.widget_experiment", BoolCodec(true))

    /**
     * `glasses.reply_page` (LATE-REPLY-NOTIF-ONLY, operator 2026-11-24): an agent reply that is not the answer of his
     * open voice turn (a typed question's answer, a late answer, a message the agent started) is also drawn on our
     * full-screen text page. OFF (the default): it reaches the glasses only as the reply notification's pop-up. No
     * phone UI.
     */
    public val GLASSES_REPLY_PAGE: SettingKey<Boolean> = SettingKey("glasses.reply_page", BoolCodec(false))

    /**
     * `widget.empty_mode` (operator 2026-11-16): what the widget run sends when the app's entry list is empty: `hide`
     * (the default) = the display settings with no widget, `no_tasks` = one entry `No tasks`. No phone UI.
     */
    public val WIDGET_EMPTY_MODE: SettingKey<WidgetEmptyMode> =
        SettingKey(
            "widget.empty_mode",
            ChoiceCodec(
                mapOf("hide" to WidgetEmptyMode.HIDE, "no_tasks" to WidgetEmptyMode.NO_TASKS),
                WidgetEmptyMode.HIDE,
            ),
        )

    /**
     * `voice.key_wait_ms`: how long the phone waits for the server's speech key (`voice.token`) of a spoken turn, in
     * ms; the turn's audio is kept in RAM meanwhile. Default 10000 (T1.460); any positive value, no upper bound of
     * ours.
     */
    public val VOICE_KEY_WAIT_MS: SettingKey<Int> =
        SettingKey("voice.key_wait_ms", IntRangeCodec(1..Int.MAX_VALUE, 10_000))

    /**
     * `voice.continue_after_reply` (T1.461, operator 2026-11-15): after an answer the Even AI window stays open and
     * his next utterance is the next turn; off = the answer stays up `voice.reply_hold_s`, then the phone closes it.
     */
    public val VOICE_CONTINUE_AFTER_REPLY: SettingKey<Boolean> =
        SettingKey("voice.continue_after_reply", BoolCodec(true))

    /** `voice.reply_hold_s`: seconds the answer stays up before the phone closes the window (continuation off). */
    public val VOICE_REPLY_HOLD_S: SettingKey<Int> = SettingKey("voice.reply_hold_s", IntRangeCodec(1..3_600, 8))

    /**
     * `voice.follow_up_silence_s`: seconds the mic listens for a follow-up after an answer (operator 2026-11-16:
     * 20); with no real phrase by then the speech stream stops and the window keeps showing the answer. 0 = Never
     * (operator 2026-11-18): the wait has no timeout; it ends on a phrase, the glasses' EXIT, a double tap or a lost
     * link. Range 0..3600.
     */
    public val VOICE_FOLLOW_UP_SILENCE_S: SettingKey<Int> =
        SettingKey("voice.follow_up_silence_s", IntRangeCodec(0..3_600, 20))

    /**
     * `voice.phrase_min_words` and `voice.phrase_min_chars` (operator 2026-11-18): only a real phrase starts his words
     * or extends a wait: a final token, or at least this many words, or at least this many letters/digits, after the
     * filler filter; an utterance below both minimums is dropped, never asked. Defaults 2 and 2; 0 turns the rule off.
     */
    public val VOICE_PHRASE_MIN_WORDS: SettingKey<Int> =
        SettingKey("voice.phrase_min_words", IntRangeCodec(0..1_000, 2))

    /** `voice.phrase_min_chars`: see [VOICE_PHRASE_MIN_WORDS]; letters and digits only, default 2. */
    public val VOICE_PHRASE_MIN_CHARS: SettingKey<Int> =
        SettingKey("voice.phrase_min_chars", IntRangeCodec(0..10_000, 2))

    /**
     * `voice.stt_keepalive_ms`: while the speech gate holds audio back, a Soniox keepalive goes to the open stream at
     * least this often (Soniox ends a stream with no audio and no keepalive for 20 s with 408). Default 10000,
     * range 1000..19000 (the provider's 20 s bound).
     */
    public val VOICE_STT_KEEPALIVE_MS: SettingKey<Int> =
        SettingKey("voice.stt_keepalive_ms", IntRangeCodec(1_000..19_000, 10_000))

    /** `voice.stt_ping_ms`: a Soniox ping and an OkHttp socket ping every this many ms (default 5000, 0 = off). */
    public val VOICE_STT_PING_MS: SettingKey<Int> =
        SettingKey("voice.stt_ping_ms", IntRangeCodec(0..60_000, 5_000))

    /** `voice.stt_retries`: retries of a timed-out or offline speech key request (3, 0 = none). */
    public val VOICE_STT_RETRIES: SettingKey<Int> =
        SettingKey("voice.stt_retries", IntRangeCodec(0..20, 3))

    /** `voice.stt_retry_backoff_ms`: the wait before the first key retry, doubled each time (500, 1000, 2000 ms). */
    public val VOICE_STT_RETRY_BACKOFF_MS: SettingKey<Int> =
        SettingKey("voice.stt_retry_backoff_ms", IntRangeCodec(0..60_000, 500))

    /** `voice.stt_renew_limit`: 408 or 5xx provider errors in a row that renew the stream (0 = no limit, default). */
    public val VOICE_STT_RENEW_LIMIT: SettingKey<Int> =
        SettingKey("voice.stt_renew_limit", IntRangeCodec(0..1_000, 0))

    /**
     * `voice.dictation_silence_s`: the phone-chat dictation stops after this many seconds with no new word (Lead
     * decision 2026-11-21 on the operator's rules R10/D5: no stop by default). 0 = Never, the default; the planned
     * choices are Never, 15, 30 and 60 s (no screen yet). Range 0..3600.
     */
    public val VOICE_DICTATION_SILENCE_S: SettingKey<Int> =
        SettingKey("voice.dictation_silence_s", IntRangeCodec(0..3_600, 0))

    /**
     * `voice.vad_*` (VOICE-VAD-SILERO): the noise gate in front of the speech stream. [VOICE_VAD_SILERO] on = the
     * Silero VAD gate (off, or the model not loading = every frame passes). Speech opens the gate when the model's
     * probability stays at or above `vad_open_pct` % for `vad_min_speech_ms`; it closes after `vad_hangover_ms` below
     * `vad_close_pct` %; `vad_pre_roll_ms` of held audio goes out first. Defaults from
     * Silero, Mentra and LiveKit (0.5 / 0.35, 250 ms, 800 ms, 600 ms).
     */
    public val VOICE_VAD_SILERO: SettingKey<Boolean> = SettingKey("voice.vad_silero", BoolCodec(true))
    public val VOICE_VAD_OPEN_PCT: SettingKey<Int> = SettingKey("voice.vad_open_pct", IntRangeCodec(1..99, 50))
    public val VOICE_VAD_CLOSE_PCT: SettingKey<Int> = SettingKey("voice.vad_close_pct", IntRangeCodec(1..99, 35))
    public val VOICE_VAD_MIN_SPEECH_MS: SettingKey<Int> =
        SettingKey("voice.vad_min_speech_ms", IntRangeCodec(0..10_000, 250))
    public val VOICE_VAD_PRE_ROLL_MS: SettingKey<Int> =
        SettingKey("voice.vad_pre_roll_ms", IntRangeCodec(0..10_000, 800))
    public val VOICE_VAD_HANGOVER_MS: SettingKey<Int> =
        SettingKey("voice.vad_hangover_ms", IntRangeCodec(0..60_000, 600))

    /** `voice.follow_up_rearm`: when the window goes back to listening after an answer ([FollowUpRearm]). */
    public val VOICE_FOLLOW_UP_REARM: SettingKey<FollowUpRearm> =
        SettingKey(
            "voice.follow_up_rearm",
            ChoiceCodec(
                mapOf(
                    "after_complete" to FollowUpRearm.AFTER_COMPLETE,
                    "on_words" to FollowUpRearm.ON_WORDS,
                    "off" to FollowUpRearm.OFF,
                ),
                FollowUpRearm.AFTER_COMPLETE,
            ),
        )

    /** `voice.follow_up_rearm_delay_ms`: ms from the glasses' STREAM_COMPLETE to the ENTER (`after_complete`). */
    public val VOICE_FOLLOW_UP_REARM_DELAY_MS: SettingKey<Int> =
        SettingKey("voice.follow_up_rearm_delay_ms", IntRangeCodec(0..Int.MAX_VALUE, 0))

    /**
     * `link.native_ai_page_beat`: the 0xE0:12 heartbeat every 4 s on the right arm while the native AI window is open
     * (the key was renamed on 2026-11-21; the app moves a value stored under the old name once, `SettingRenames`).
     */
    public val LINK_NATIVE_AI_PAGE_BEAT: SettingKey<Boolean> = SettingKey("link.native_ai_page_beat", BoolCodec(true))

    /**
     * `voice.filter_fillers`: whether pure filler words ("э-э", "uh", "euh") are taken out of what he said, in the
     * live text and the finals (T1.459). On unless he turns it off; there is no screen for it yet.
     */
    public val VOICE_FILTER_FILLERS: SettingKey<Boolean> = SettingKey("voice.filter_fillers", BoolCodec(true))

    /**
     * `voice.filler_languages`: the languages whose filler tables are applied together to what he said, written
     * `ru,uk,en,fr` (the default: all four, because he switches languages mid-conversation). Not tied to the app's UI
     * language. A language with no table adds nothing; an empty list filters nothing. No screen sets it yet.
     */
    public val VOICE_FILLER_LANGUAGES: SettingKey<List<String>> =
        SettingKey("voice.filler_languages", IdListCodec(languageCode, Int.MAX_VALUE, listOf("ru", "uk", "en", "fr")))

    /**
     * `voice.filler_languages_roster` (I-15b, v4): every language that has a row on the Filler words page, built-in
     * and added alike, in the page's order, written `ru,uk,en,fr,sv`; `voice.filler_languages` is the switched-on
     * subset of it. Absent, it reads as the marker [FILLER_ROSTER_UNSET] alone (the first-start seeding has not run);
     * a stored empty list means he removed every language and is never seeded again.
     */
    public val VOICE_FILLER_LANGUAGES_ROSTER: SettingKey<List<String>> =
        SettingKey(
            "voice.filler_languages_roster",
            IdListCodec(languageCode, Int.MAX_VALUE, listOf(FILLER_ROSTER_UNSET)),
        )

    /** The one entry of an absent `voice.filler_languages_roster`; never a language code. */
    public const val FILLER_ROSTER_UNSET: String = "-"

    /**
     * `glasses.brightness_max`: the firmware level the slider's 100 % stands for (T1.462); the slider value v goes
     * out as max(2, v x max / 100). 100 = the 0..100 scale the references point to; set it after the hardware
     * read-back if the glasses keep another scale (1..50, 0..42). Outside 2..100 it clamps to the nearer end.
     */
    public val BRIGHTNESS_MAX: SettingKey<Int> = SettingKey("glasses.brightness_max", IntRangeCodec(2..100, 100))

    /**
     * `link.connecting_limit_s`: seconds a direct glasses connect may stay CONNECTING before the attempt is dropped
     * and the retry ladder goes on; 0 = no limit. Default 40, the per-attempt cap of open-g2-hub
     * (`lib/hub/hub_controller.dart`, `connect().timeout(40 s)`), above the 36 s our own connect steps allow (GATT 20,
     * MTU 5, discovery 5, auth soft wait 6). A background connect of the waiting mode has no limit (spec B-34).
     */
    public val LINK_CONNECTING_LIMIT_S: SettingKey<Int> =
        SettingKey("link.connecting_limit_s", IntRangeCodec(0..Int.MAX_VALUE, 40))

    /**
     * `link.keepalive_wake` (base F2 #12, the operator's APK 5336 log: keep-alive gaps of 5-43 min with the screen
     * off): the 60 s keep-alive and the reconnect waits also run on a wake-up alarm allowed while idle
     * (`setAndAllowWhileIdle`, no exact-alarm permission), each holding the CPU a few seconds; off = their uptime
     * timers only, which stop while the phone sleeps. Default on.
     */
    public val LINK_KEEPALIVE_WAKE: SettingKey<Boolean> = SettingKey("link.keepalive_wake", BoolCodec(true))

    /** `link.retry_max_s`: the longest wait of the reconnect ladder 2, 6, 10, 10 ... s (spec K-08); default 10. */
    public val LINK_RETRY_MAX_S: SettingKey<Int> = SettingKey("link.retry_max_s", IntRangeCodec(1..Int.MAX_VALUE, 10))

    /**
     * `link.waiting_after_s`: how long the ladder runs without a link before the app waits for the glasses with a
     * background connect (spec K-09); default 600 (10 min); 0 = never, the ladder goes on.
     */
    public val LINK_WAITING_AFTER_S: SettingKey<Int> =
        SettingKey("link.waiting_after_s", IntRangeCodec(0..Int.MAX_VALUE, 600))

    /**
     * `notifications.app_icon_badge` (NOTIF-1, operator 2026-11-15): whether the launcher icon shows the dot or count
     * for the app's ongoing link notification. Off unless he turns it on (Settings, App icon badge); the notification
     * itself stays.
     */
    public val APP_ICON_BADGE: SettingKey<Boolean> = SettingKey("notifications.app_icon_badge", BoolCodec(false))

    /**
     * `notifications.enabled` (spec notification-forwarding §9): the master switch of notification forwarding into
     * the glasses' own list. Off: the listener component is disabled and keeps nothing.
     */
    public val NOTIFICATIONS_ENABLED: SettingKey<Boolean> = SettingKey("notifications.enabled", BoolCodec(false))

    /** `notifications.apps`: the packages he switched on one by one; empty (none) by default; no count limit. */
    public val NOTIFICATION_APPS: SettingKey<List<String>> =
        SettingKey("notifications.apps", IdListCodec(packageName, Int.MAX_VALUE, emptyList()))

    /** `notifications.auto_display`: the glasses pop an item up (Auto display); ours is off by default. */
    public val NOTIFICATION_AUTO_DISPLAY: SettingKey<Boolean> =
        SettingKey("notifications.auto_display", BoolCodec(false))

    /** `notifications.dnd`: the glasses' "Don't disturb other features" switch, on by default. */
    public val NOTIFICATION_DND: SettingKey<Boolean> = SettingKey("notifications.dnd", BoolCodec(true))

    /** `notifications.display_time_s`: the glasses' Display time, one of 3, 5, 10 s; default 5. */
    public val NOTIFICATION_DISPLAY_TIME_S: SettingKey<Int> =
        SettingKey("notifications.display_time_s", IntChoiceCodec(listOf(3, 5, 10), 5))

    /** `notifications.mask_codes`: digit runs of 4-10 become `••••` before the cut (Hide codes); on by default. */
    public val NOTIFICATION_MASK_CODES: SettingKey<Boolean> = SettingKey("notifications.mask_codes", BoolCodec(true))

    /** `notifications.include_ongoing`: ongoing and foreground-service items are sent too; off by default. */
    public val NOTIFICATION_INCLUDE_ONGOING: SettingKey<Boolean> =
        SettingKey("notifications.include_ongoing", BoolCodec(false))

    /** `notifications.queue_max`: waiting send-queue items; 0 (default) = no limit, overflow drops the new one. */
    public val NOTIFICATION_QUEUE_MAX: SettingKey<Int> =
        SettingKey("notifications.queue_max", IntRangeCodec(0..Int.MAX_VALUE, 0))

    /**
     * `notifications.reply_screen_chars` (REPLY-ONE-SCREEN, operator 2026-11-24, R16): how many characters of an agent
     * reply our own reply notification carries, so that the glasses' pop-up shows it on one screen without the
     * firmware's scroll mark. Default 150 (about three lines of 48 characters; no reference gives the pop-up's
     * capacity, so this stands in until one lens measurement); 0 = no cut (the driver's 511-byte cap still applies).
     * Read at every post. No screen for it yet.
     */
    public val NOTIFICATION_REPLY_SCREEN_CHARS: SettingKey<Int> =
        SettingKey("notifications.reply_screen_chars", IntRangeCodec(0..Int.MAX_VALUE, 150))

    /**
     * `weather.refresh_minutes` (WEATHER-PHONE, Lead 2026-11-16): minutes between two weather requests to our server
     * while the app or the link service runs (besides the request on connect and on a move of about 1 km). Default
     * 30; any positive value, no upper bound of ours. No screen for it yet.
     */
    public val WEATHER_REFRESH_MINUTES: SettingKey<Int> =
        SettingKey("weather.refresh_minutes", IntRangeCodec(1..Int.MAX_VALUE, 30))

    /**
     * `weather.glasses` (WEATHER-PHONE, security review I-5): whether the phone sends its weather to the glasses'
     * dashboard. Default ON; OFF keeps the weather on the phone only and sends no weather frame. No screen for it yet.
     */
    public val WEATHER_GLASSES: SettingKey<Boolean> = SettingKey("weather.glasses", BoolCodec(true))

    /**
     * `ui.composer_max_lines` (COMPOSER-EXPAND, operator 2026-11-22 13:13, R16): the most text lines the chat's
     * message field shows before it scrolls inside. Default 6; 0 = no line cap (the share rule still applies); 1 and
     * 2 count as 3, the layout floor. Phone-local; read at every layout pass.
     */
    public val UI_COMPOSER_MAX_LINES: SettingKey<Int> =
        SettingKey("ui.composer_max_lines", IntRangeCodec(0..Int.MAX_VALUE, 6))

    /**
     * `ui.composer_max_share`: the most of the space between the app bar and the keyboard (the bottom bar with no
     * keyboard) the composer block (agent chip band, field, gap) may take, in percent. Default 50; 0 = no share rule.
     */
    public val UI_COMPOSER_MAX_SHARE: SettingKey<Int> =
        SettingKey("ui.composer_max_share", IntRangeCodec(0..100, 50))

    /** `ui.composer_expand`: the expand glyph and the full-screen message editor. Default ON; OFF = neither. */
    public val UI_COMPOSER_EXPAND: SettingKey<Boolean> = SettingKey("ui.composer_expand", BoolCodec(true))

    internal val fixed: List<SettingKey<*>> =
        listOf(
            AUTO_OFF_S,
            CLOCK_24H,
            UNITS_METRIC,
            WIDGETS_ENABLED,
            DASHBOARD_LAYOUT,
            FACE_SIDE,
            FACE_PACK,
            DASHBOARD_CARDS,
            TALK_AFTER_ANSWER,
            TALK_FOLLOW_UP_S,
            BRIGHTNESS,
            BRIGHTNESS_AUTO,
            HUD_PAUSED,
            WIDGET_EXPERIMENT,
            GLASSES_REPLY_PAGE,
            WIDGET_EMPTY_MODE,
            VOICE_KEY_WAIT_MS,
            VOICE_CONTINUE_AFTER_REPLY,
            VOICE_REPLY_HOLD_S,
            VOICE_FOLLOW_UP_SILENCE_S,
            VOICE_FOLLOW_UP_REARM,
            VOICE_FOLLOW_UP_REARM_DELAY_MS,
            VOICE_PHRASE_MIN_WORDS,
            VOICE_PHRASE_MIN_CHARS,
            VOICE_STT_KEEPALIVE_MS,
            VOICE_STT_PING_MS,
            VOICE_STT_RETRIES,
            VOICE_STT_RETRY_BACKOFF_MS,
            VOICE_STT_RENEW_LIMIT,
            VOICE_DICTATION_SILENCE_S,
            VOICE_VAD_SILERO,
            VOICE_VAD_OPEN_PCT,
            VOICE_VAD_CLOSE_PCT,
            VOICE_VAD_MIN_SPEECH_MS,
            VOICE_VAD_PRE_ROLL_MS,
            VOICE_VAD_HANGOVER_MS,
            LINK_NATIVE_AI_PAGE_BEAT,
            VOICE_FILTER_FILLERS,
            VOICE_FILLER_LANGUAGES,
            VOICE_FILLER_LANGUAGES_ROSTER,
            BRIGHTNESS_MAX,
            LINK_CONNECTING_LIMIT_S,
            LINK_KEEPALIVE_WAKE,
            LINK_RETRY_MAX_S,
            LINK_WAITING_AFTER_S,
            APP_ICON_BADGE,
            NOTIFICATIONS_ENABLED,
            NOTIFICATION_APPS,
            NOTIFICATION_AUTO_DISPLAY,
            NOTIFICATION_DND,
            NOTIFICATION_DISPLAY_TIME_S,
            NOTIFICATION_MASK_CODES,
            NOTIFICATION_INCLUDE_ONGOING,
            NOTIFICATION_QUEUE_MAX,
            NOTIFICATION_REPLY_SCREEN_CHARS,
            WEATHER_REFRESH_MINUTES,
            WEATHER_GLASSES,
            UI_COMPOSER_MAX_LINES,
            UI_COMPOSER_MAX_SHARE,
            UI_COMPOSER_EXPAND,
        )

    /**
     * `face.slots.<pack id>`: slot id to glance kind (or `none`), at most four entries; empty means the pack's own
     * defaults. Null when [pack] is not a pack id.
     */
    public fun faceSlots(pack: String): SettingKey<Map<String, String>>? =
        if (packId.matches(pack)) SettingKey(FACE_SLOTS + pack, SlotMapCodec(slotId, glanceKind, MAX_SLOTS)) else null

    /**
     * `voice.filler_words.<language>` (I-15, v4 of I-15b): the ONE word list of a language, seeded from its shipped
     * table when the language joins the roster, then edited by him; written `a,b,c`, each a word or a phrase of single
     * spaces ([normalFillerWord]), a seeded table line keeping its ` @unit` mark; empty by default. It stays on the
     * phone and is the only list the filter reads. Null when [language] is not a language code.
     */
    public fun fillerWords(language: String): SettingKey<List<String>>? =
        if (fillerLanguage.matches(language)) {
            SettingKey(FILLER_WORDS + language, IdListCodec(storedFillerWord, Int.MAX_VALUE, emptyList()))
        } else {
            null
        }

    /** [text] as the filter keeps it (trimmed, lower case, single spaces), or null if it is no filler word. */
    public fun normalFillerWord(text: String): String? =
        text
            .trim()
            .lowercase()
            .split(whitespace)
            .joinToString(" ")
            .takeIf { fillerWord.matches(it) }
}
