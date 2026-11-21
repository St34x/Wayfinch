// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.conversation.FillerRoster
import app.hudcompanion.core.settings.SettingKey
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore

/**
 * The values a number row offers, in seconds, in ascending order: the rows of its bottom sheet (no stepper, operator
 * 2026-11-17). The list is the UI's, not a limit: the key keeps its own range.
 */
internal class StepLadder(
    val steps: List<Int>,
) {
    init {
        require(steps.isNotEmpty() && steps == steps.distinct().sorted()) { "a ladder is ascending and not empty" }
    }
}

/**
 * One number setting of the Voice page: the [key], how many stored units make a second, its [ladder] and whether the
 * sheet ends with `Never` ([never]). `Never` is the stored value 0; the key keeps it only when its range starts at 0
 * (VOICE-FOLLOWUP-FILTER widens `voice.follow_up_silence_s` to 0..3600); before that the store clamps a 0 to 1.
 */
internal class StepSetting(
    val key: SettingKey<Int>,
    val perSecond: Int,
    val ladder: StepLadder,
    val never: Boolean = false,
) {
    /** The stored value shown in whole seconds. */
    fun seconds(stored: Int): Int = stored / perSecond

    /** The stored value of [seconds]. */
    fun withSeconds(seconds: Int): Int = seconds * perSecond

    /** Whether [stored] is the `Never` row of this setting. */
    fun isNever(stored: Int): Boolean = never && stored == NEVER_STORED

    /**
     * The stored values the sheet lists, top to bottom: the ladder, a [stored] value that is not on it as one more
     * row in its place (he set it another way: it stays visible and checked), then `Never` last if the setting has it.
     */
    fun choices(stored: Int): List<Int> {
        val own = ladder.steps.map(::withSeconds)
        val listed = if (stored in own || stored == NEVER_STORED) own else (own + stored).sorted()
        return if (never) listed + NEVER_STORED else listed
    }

    /** Writes [stored] to the key; returns the value the key reads back (a refused value reads as its default). */
    fun write(
        store: SettingsStore,
        stored: Int,
    ): Int {
        store.set(key, stored)
        return store.get(key)
    }

    private companion object {
        const val NEVER_STORED = 0
    }
}

/** What the Voice page shows and decides, without a view: the number settings and their ladder. */
@Suppress("MagicNumber") // the numbers are the ladder's data
internal object VoiceModel {
    private val ladder = StepLadder(listOf(2, 3, 5, 8, 10, 15, 20, 30, 45, 60, 120, 300, 600))

    /** The follow-up wait: 5 to 30 s in fives, then `Never` (operator 2026-11-18); the one place of these values. */
    private val followUpLadder = StepLadder(listOf(5, 10, 15, 20, 25, 30))

    val FOLLOW_UP = StepSetting(SettingKeys.VOICE_FOLLOW_UP_SILENCE_S, 1, followUpLadder, never = true)
    val REPLY_HOLD = StepSetting(SettingKeys.VOICE_REPLY_HOLD_S, 1, ladder)
    val KEY_WAIT = StepSetting(SettingKeys.VOICE_KEY_WAIT_MS, 1_000, ladder)

    /** The silence wait counts only while the window stays open after an answer. */
    fun followUpActive(continueAfterReply: Boolean): Boolean = continueAfterReply

    /** The reading time counts only when the phone closes the window itself after the answer. */
    fun replyHoldActive(continueAfterReply: Boolean): Boolean = !continueAfterReply
}

/** Why a typed word was not added. */
internal enum class WordProblem { EMPTY, INVALID, KNOWN }

/** The list after an add: [words] (unchanged when [problem] is not null) and what went wrong, if anything. */
internal class WordAdd(
    val words: List<String>,
    val problem: WordProblem?,
)

/** The ONE word list of a language (v4): what an add and a one-tap remove make of it. No limit on its size. */
internal object FillerWordsModel {
    /**
     * [input] made a word by [SettingKeys.normalFillerWord], appended to [words] unless it is empty, no word or
     * already in the list (any case; a seeded entry compares without its ` @unit` mark).
     */
    fun add(
        words: List<String>,
        input: String,
    ): WordAdd {
        val word = SettingKeys.normalFillerWord(input)
        val problem =
            when {
                input.isBlank() -> WordProblem.EMPTY
                word == null -> WordProblem.INVALID
                words.any { FillerRoster.plain(it) == word } -> WordProblem.KNOWN
                else -> null
            }
        return if (problem == null && word != null) WordAdd(words + word, null) else WordAdd(words, problem)
    }

    /** [words] without the entry shown as [word] (the page shows a seeded entry without its mark). */
    fun remove(
        words: List<String>,
        word: String,
    ): List<String> = words.filterNot { FillerRoster.plain(it) == FillerRoster.plain(word) }
}

/**
 * The on/off switches of the filler languages (I-15b; v4, operator 2026-11-20 ~11:00): each language row of the roster
 * has a switch that adds it to or removes it from `voice.filler_languages`, the list the filter reads for every
 * stream, always a subset of the roster in roster order. No view here; the language rows call it.
 */
internal object FillerLanguagesModel {
    /** Whether [code] is in [listed], i.e. its stored list applies. */
    fun isOn(
        listed: List<String>,
        code: String,
    ): Boolean = code in listed

    /**
     * [listed] with [code] switched [on]: the languages of [roster] that are on, in roster order. Off removes only
     * that code; a code outside [roster] is never added.
     */
    fun switched(
        listed: List<String>,
        code: String,
        on: Boolean,
        roster: List<String>,
    ): List<String> = roster.filter { if (it == code) on else it in listed }

    /** Writes `voice.filler_languages` with [code] switched [on] (after the first-start seeding); returns it. */
    fun set(
        store: SettingsStore,
        code: String,
        on: Boolean,
    ): List<String> {
        FillerRoster.migrate(store)
        val now = switched(store.get(SettingKeys.VOICE_FILLER_LANGUAGES), code, on, FillerRoster.roster(store))
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, now)
        return store.get(SettingKeys.VOICE_FILLER_LANGUAGES)
    }

    /** How many languages of the roster are switched on: the N of the Voice row's `On · N languages`. */
    fun onCount(store: SettingsStore): Int {
        val listed = store.get(SettingKeys.VOICE_FILLER_LANGUAGES)
        return FillerRoster.roster(store).count { it in listed }
    }
}
