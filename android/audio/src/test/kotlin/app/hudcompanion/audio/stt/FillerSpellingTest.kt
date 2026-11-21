// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.stt

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The union filter of all four tables (the default of `voice.filler_languages`) on every spelling a transcript may
 * give: dashes, held letters, repeated parts, the punctuation after a filler, sentences that mix languages.
 */
class FillerSpellingTest {
    private val all = requireNotNull(FillerTables.filterFor(listOf("ru", "uk", "en", "fr")))

    private fun assertCleaned(
        expected: String,
        text: String,
    ) = assertEquals(expected, all.clean(text), text)

    private fun assertUntouched(text: String) = assertSame(text, all.clean(text), "unchanged byte for byte: $text")

    @Test
    fun `the union holds the four tables in the asked order`() {
        assertEquals(listOf("ru", "uk", "en", "fr"), all.languages)
        val single = listOf("ru", "uk", "en", "fr").map { requireNotNull(FillerTables.filterFor(listOf(it))).size }
        assertTrue(all.size >= single.max() && all.size <= single.sum(), "union size ${all.size} of $single")
        assertEquals(listOf("en", "ru"), FillerTables.filterFor(listOf("EN-gb", "de", "ru_RU", "en"))?.languages)
    }

    @Test
    fun `every spelling of every language goes, mid-sentence and at the start with the capital passed on`() {
        val spellings =
            "э ээ эээ ээээ э-э э-э-э э-э-э-э эм эмм эммм мм ммм мммм м-м м-м-м хм хмм хммм а-а а-а-а а-а-а-а " +
                "е-е е-е-е е-е-е-е емм еммм " +
                "uh uhh uhhh um umm ummm uhm uhmm hmm hmmm mmm mmmm erm ermm " +
                "euh euhh euhhh euuh heu heuu humm hummm"
        for (word in spellings.split(" ")) {
            assertCleaned("Да, да", "Да, $word, да")
            assertCleaned("Да", "${word.replaceFirstChar { it.uppercase() }}, да")
            assertCleaned("Ok", "${word.uppercase()} ok")
        }
    }

    @Test
    fun `a filler written with any hyphen or dash goes like the one with the ascii hyphen`() {
        for (dash in listOf("-", "\u2010", "\u2011", "\u2012", "\u2013", "\u2014", "\u2212")) {
            assertCleaned("Я думаю", "Э${dash}э, я думаю")
            assertCleaned("Я думаю", "Э${dash}э${dash}э${dash}э я думаю")
            assertCleaned("Я хотів", "Е${dash}е, я хотів")
            assertCleaned("Да", "М${dash}м, да")
            assertCleaned("Ну, понятно", "А${dash}а, ну, понятно")
        }
    }

    @Test
    fun `the comma, three dots, the ellipsis or a dash after a filler go with it and the capital passes on`() {
        assertCleaned("Я думаю", "Э-э... я думаю")
        assertCleaned("Я думаю", "Э-э\u2026 я думаю")
        assertCleaned("Я думаю", "Э-э \u2014 я думаю")
        assertCleaned("Я думаю", "Э-э\u2013 я думаю")
        assertCleaned("I think so", "Um... I think so")
        assertCleaned("Je pense", "Euh\u2026 je pense")
        assertCleaned("Я думаю, что да", "Я думаю, э-э... что да")
        assertCleaned("Так. Давай", "Так. Хм... давай")
        assertCleaned("It is \u2014 fine", "It is \u2014 um \u2014 fine")
        assertCleaned("я думаю", "я э-э... думаю")
        assertCleaned("Я думаю.", "Я думаю, хм.")
    }

    @Test
    fun `fillers of all four languages go from one sentence that mixes them`() {
        assertCleaned("I mean, давай позже", "Э-э, I mean, euh, давай hmm позже")
        assertCleaned("So, je pense, что да", "So, э-э, je pense, um, что да")
        assertCleaned("Привіт, hello, salut", "Е-е, привіт, ммм, hello, euh, salut")
        assertCleaned("", "Ммм, uh, euh, хм, е-е")
    }

    @Test
    fun `letters inside other words never change`() {
        assertUntouched("Эта эмблема и поэма, Эмма и хмель")
        assertUntouched("Hummus, a humble umbrella and the uhlan")
        assertUntouched("I hum a tune and buy 5 mm screws")
        assertUntouched("L'humour, l'humus et le heurt")
        assertUntouched("um-brella, sub-um, эм-эм, э-то, м-да, ммм-да")
        assertUntouched("Москва\u2013Петербург и 3\u22122")
    }

    @Test
    fun `the words an operator named as real words stay in every language of the union`() {
        val realWords =
            "ем ну типа значит как короче а типу значить " +
                "like so well er i you ben bah bon quoi alors hum"
        realWords.split(" ").forEach { word -> assertUntouched("Say $word, then $word and $word.") }
        assertUntouched("Я ем яблоко, а он ест")
    }

    @Test
    fun `a unit-like filler stays right after a number and goes everywhere else`() {
        val kept = listOf("5 мм", "2,5 мм", "2.5 мм", "5-7 мм", "5\u20137 мм", "Болт 12 мм и гайка", "Це 5 мм.", "5 ММ")
        for (text in kept) {
            assertUntouched(text)
            assertSame(text, FillerTables.filterFor(listOf("ru"))?.clean(text), text)
            assertSame(text, FillerTables.filterFor(listOf("uk"))?.clean(text), text)
        }
        assertCleaned("ну да", "мм, ну да")
        assertCleaned("Ну да", "Мм, ну да")
        assertCleaned("Да", "Ммм... да")
        assertCleaned("Да", "Мм... да")
        assertCleaned("Да", "Да, мм")
        assertCleaned("Да.", "Да, мм.")
        assertCleaned("Да. Хорошо", "Да, мм. Хорошо")
        assertCleaned("", "мм")
        assertCleaned("5", "5 ммм")
        assertCleaned("Да, 5 мм", "Да, 5 мм, мм")
        assertCleaned("5 мм, да", "5 мм, мм, да")
        assertCleaned("5, да", "5, мм, да")
        assertCleaned("Размер, да", "Размер, мм, да")
        assertCleaned("5 мм и 6 мм", "5 мм и э-э 6 мм")
        assertCleaned("Я думаю", "Э-э... я думаю")
        assertCleaned("Привіт", "Мм, привіт")
    }

    @Test
    fun `a filler of his own marked as a unit gets the same guard, and the table words without the mark do not`() {
        val list = FillerTables.shipped("ru") + listOf("ыы @unit", "эээ")
        val own = requireNotNull(FillerTables.filterFor(listOf("ru"), mapOf("ru" to list)))
        assertSame("5 ыы", own.clean("5 ыы"))
        assertEquals("Да", own.clean("Ыы, да"))
        assertEquals("5", own.clean("5 эээ"))
        assertEquals(requireNotNull(FillerTables.filterFor(listOf("ru"))).size + 2, own.size)
        assertEquals("5 да", all.clean("5 хм да"))
        assertEquals("5 да", all.clean("5 um да"))
    }

    @Test
    fun `his words join the stored list of their language with the same spelling rules, only while it is listed`() {
        // v4 (operator 2026-11-20 ~11:00): the stored list of a language is the shipped seed plus his words, and only
        // the lists of the listed languages apply; a list with no table filters too
        val langs = listOf("ru", "uk", "en", "fr")
        val seeded = langs.associateWith(FillerTables::shipped)
        val own = seeded + ("uk" to FillerTables.shipped("uk") + listOf(" Ыы ", "бр-р", "not a word!", ""))
        val mine = requireNotNull(FillerTables.filterFor(langs, own))
        assertEquals(all.size + 2, mine.size)
        assertEquals("Да, да", mine.clean("Да, ыыыы, да"))
        assertEquals("Да", mine.clean("Брр\u2013р, да"))
        assertEquals("Да", mine.clean("Э-э, да"))
        assertEquals(all.size, requireNotNull(FillerTables.filterFor(langs, seeded)).size)
        assertNull(FillerTables.filterFor(langs, emptyMap()), "no stored list: nothing is removed")
        val lists = mapOf("en" to FillerTables.shipped("en"), "ru" to listOf("ыы"))
        val other = requireNotNull(FillerTables.filterFor(listOf("en"), lists))
        assertEquals(listOf("en"), other.languages)
        assertEquals("Ыыы, да", other.clean("Um, ыыы, да"), "ru is not asked for: his russian word stays")
        assertEquals(null, FillerTables.filterFor(emptyList(), mapOf("ru" to listOf("ыы"))))
        assertEquals("Hallo", FillerTables.filterFor(listOf("de"), mapOf("de" to listOf("äh")))?.clean("Äh, hallo"))
    }

    @Test
    fun `a phrase, a digit or an apostrophe of his own is matched as a whole word, the space as any run of spaces`() {
        val mine = mapOf("ru" to listOf("как бы", "в 2 слова"), "fr" to listOf("c'est-à-dire"))
        val own = requireNotNull(FillerTables.filterFor(listOf("ru", "fr"), mine))
        assertEquals("Привет", own.clean("Как  бы, привет"))
        assertEquals("Да", own.clean("Да, в 2 слова"))
        assertEquals("Oui", own.clean("C'est-à-dire, oui"))
        assertSame("Какбы да", own.clean("Какбы да"))
        assertSame("в 22 слова", own.clean("в 22 слова"))
    }

    @Test
    fun `the count is the number of fillers taken out and zero for a text without one`() {
        assertEquals("Привет" to 3, all.cleanCounted("Э-э, эм, ммм, привет"))
        assertEquals("I go" to 2, all.cleanCounted("I um... go hmm"))
        val plain = "Я ем яблоко"
        val (same, none) = all.cleanCounted(plain)
        assertSame(plain, same)
        assertEquals(0, none)
    }
}
