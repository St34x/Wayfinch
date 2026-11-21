// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.stt

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** One language's filler table alone on real sentences, and the tables it reads (one file per language). */
class FillerFilterTest {
    private fun clean(
        language: String,
        text: String,
    ): String = requireNotNull(FillerTables.filterFor(listOf(language))) { "no table for $language" }.clean(text)

    private fun assertCleaned(
        language: String,
        expected: String,
        text: String,
    ) = assertEquals(expected, clean(language, text), text)

    private fun assertUntouched(
        language: String,
        text: String,
    ) {
        val filter = requireNotNull(FillerTables.filterFor(listOf(language)))
        assertSame(text, filter.clean(text), "unchanged byte for byte: $text")
    }

    @Test
    fun `russian fillers are removed with their comma and the sentence keeps its capital`() {
        assertCleaned("ru", "Я хотел узнать, который час", "Э-э, я хотел узнать, который час")
        assertCleaned("ru", "Я, думаю, что завтра будет дождь", "Я, э-э, думаю, что завтра будет дождь")
        assertCleaned("ru", "Мне нужно позвонить маме", "Мне нужно эм позвонить маме")
        assertCleaned("ru", "Дай подумать", "Ммм, дай подумать")
        assertCleaned("ru", "Это просто красиво.", "Это просто э-э-э красиво.")
        assertCleaned("ru", "Понятно", "А-а, понятно")
        assertCleaned("ru", "Так. Давай", "Так. Эм, давай")
    }

    @Test
    fun `russian sentences with no filler come back byte for byte, the verb to eat included`() {
        assertUntouched("ru", "Я ем яблоко и пью чай")
        assertUntouched("ru", "Мы с мамой едим, а он ест и ем")
        assertUntouched("ru", "Ну, типа, значит, давай завтра")
        assertUntouched("ru", "Эта эмблема и эти поэмы лежат в эмали")
        assertUntouched("ru", "Скажи а, потом б")
        assertUntouched("ru", "")
        assertUntouched("ru", "   ")
    }

    @Test
    fun `ukrainian fillers are removed and the capital passes on`() {
        assertCleaned("uk", "Я хотів запитати, скільки коштує", "Е-е, я хотів запитати, скільки коштує")
        assertCleaned("uk", "Це, дуже добре", "Це, емм, дуже добре")
        assertCleaned("uk", "Не знаю", "Ммм, не знаю")
        assertUntouched("uk", "Це дуже добре, ну і що")
    }

    @Test
    fun `english fillers are removed in any case and the filler at the end takes its full stop along`() {
        assertCleaned("en", "I wanted to ask what time it is", "Um, I wanted to ask what time it is")
        assertCleaned("en", "So, what's the weather like in Paris?", "So, uh, what's the weather like in Paris?")
        assertCleaned("en", "I think, that is right.", "I think, hmm, that is right.")
        assertCleaned("en", "What is it", "UHM what is it")
        assertCleaned("en", "Call me back.", "Call me back, erm.")
        assertCleaned("en", "Call me back", "Call me back uh")
        assertUntouched("en", "Well, like, you know, I mean it")
        assertUntouched("en", "A humble umbrella hums")
    }

    @Test
    fun `french fillers are removed and ben stays`() {
        assertCleaned("fr", "Je voulais demander l'heure", "Euh, je voulais demander l'heure")
        assertCleaned("fr", "Alors, quelle heure est-il ?", "Alors, heu, quelle heure est-il ?")
        assertCleaned("fr", "D'accord.", "Humm, d'accord.")
        assertCleaned("fr", "Je pense que oui.", "Je pense que oui, euh.")
        assertUntouched("fr", "Ben, je ne sais pas, quoi")
        assertUntouched("fr", "L'humour et l'humus")
    }

    @Test
    fun `a filler is a whole word only, never a piece of another word or a hyphenated one`() {
        assertUntouched("en", "The umpire and the uhlan went home")
        assertUntouched("en", "um-brella and sub-um")
        assertUntouched("ru", "эм-эм и э-то и эх")
        assertCleaned("en", "I will go", "I will um go")
        assertCleaned("en", "I (will) go", "I (will) uh go")
    }

    @Test
    fun `several fillers in a row all go and an utterance of fillers only is empty`() {
        assertCleaned("ru", "Привет", "Э-э, эм, ммм, привет")
        assertCleaned("en", "", "Um, uh, hmm")
        assertCleaned("ru", "", "э")
    }

    @Test
    fun `a table asked alone applies only its own language`() {
        assertUntouched("ru", "Я сказал uh, um и euh")
        assertUntouched("en", "Он сказал э-э, эм и ммм")
        assertUntouched("fr", "He said uh and um and э-э")
        assertCleaned("uk", "Він сказав", "Він сказав емм")
        assertUntouched("ru", "Он сказал ем")
        assertUntouched("uk", "Він сказав ем")
    }

    @Test
    fun `a table is read for ru, uk, en and fr in any spelling of the tag and for no other language`() {
        for (tag in listOf("ru", "RU", "ru-RU", "uk_UA", "en-GB", "fr-CA", "EN")) {
            assertNotNull(FillerTables.filterFor(listOf(tag)), tag)
        }
        for (tag in listOf("", "de", "es-ES", "x", "../ru", "ru/../en", "r u", "russian", "*", "1")) {
            assertNull(FillerTables.filterFor(listOf(tag)), tag)
        }
        assertNull(FillerTables.filterFor(emptyList()))
    }

    @Test
    fun `the tables keep only pure fillers, none of the words an operator named as real words`() {
        val realWords =
            mapOf(
                "ru" to listOf("ем", "ну", "типа", "значит", "как", "короче", "а"),
                "uk" to listOf("ну", "типу", "значить"),
                "en" to listOf("like", "so", "well", "er", "i", "you"),
                "fr" to listOf("ben", "bah", "bon", "quoi", "alors"),
            )
        realWords.forEach { (language, words) ->
            words.forEach { word -> assertUntouched(language, "Say $word, then $word and $word.") }
        }
    }
}
