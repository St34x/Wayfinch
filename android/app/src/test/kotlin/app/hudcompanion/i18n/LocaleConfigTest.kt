// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.i18n

import app.hudcompanion.sat.all
import app.hudcompanion.sat.android
import app.hudcompanion.sat.androidRoot
import app.hudcompanion.sat.parseXml
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * QA of T1.74: the locale config that AGP generates (`generateLocaleConfig = true`) lists exactly the locales that
 * have a `values-<lang>` folder in some module, plus the unqualified locale of `resources.properties`; and that
 * unqualified locale is the one [UiLocale] reports when no app locale is set. The generated file exists after
 * `assembleDebug` (the order `make test-android` runs); a run of the tests alone skips the two tests that read it.
 */
class LocaleConfigTest {
    private fun folderLocales(): Set<String> = valuesDirs().mapNotNull { localeOf(it.name) }.toSet()

    private fun generatedConfigs(): List<File> {
        val generated = File(androidRoot, "app/build/generated/res/localeConfig")
        val configs = generated.walkTopDown().filter { it.name == "_generated_res_locale_config.xml" }.toList()
        assumeTrue(configs.isNotEmpty(), "no generated locale config under $generated: run assembleDebug first")
        return configs
    }

    private fun listed(config: File): List<String> =
        parseXml(config.readText()).all("locale").map { it.android("name").orEmpty() }

    @Test
    fun `a values folder maps to a locale only when its first qualifier is a language`() {
        val expected =
            mapOf(
                "values" to null,
                "values-fr" to "fr",
                "values-en-rGB" to "en-GB",
                "values-zh-rTW" to "zh-TW",
                "values-b+sr+Latn" to "sr-Latn",
                "values-fr-night" to "fr",
                "values-night" to null,
                "values-v31" to null,
                "values-land" to null,
                "values-ldrtl" to null,
                "values-sw600dp" to null,
                "values-car" to null,
                "values-xhdpi" to null,
            )
        assertEquals(expected, expected.keys.associateWith { localeOf(it) })
    }

    @Test
    fun `the unqualified resource locale is the locale UiLocale reports without an app locale`() {
        assertEquals(unqualifiedLocale(), UiLocale.tag(emptyList()))
    }

    @Test
    fun `the generated locale config lists en and every values folder locale of every module once`() {
        val expected = folderLocales() + unqualifiedLocale()
        for (config in generatedConfigs()) {
            val names = listed(config)
            assertEquals(expected, names.toSet(), config.path)
            assertEquals(names.size, names.toSet().size, "a locale is listed twice in ${config.path}")
        }
    }

    @Test
    fun `the generated locale config names the unqualified locale as its default`() {
        for (config in generatedConfigs()) {
            val root = parseXml(config.readText()).documentElement
            assertEquals(unqualifiedLocale(), root.getAttribute("android:defaultLocale"), config.path)
        }
    }
}
