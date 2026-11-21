// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

/**
 * T1.74: the string catalogs of the Android modules agree with each other and with how lint and the locale config read
 * them. Each check is a function of a source tree: the tests run it on this repository and on small planted trees.
 */
class StringCatalogTest {
    private fun xml(vararg entries: String) = "<resources>${entries.joinToString("")}</resources>"

    private fun string(
        name: String,
        value: String = name,
        attributes: String = "",
    ) = "<string name=\"$name\"$attributes>$value</string>"

    private fun withTree(
        files: Map<String, String>,
        check: (File) -> Unit,
    ) {
        val root = Files.createTempDirectory("catalog").toFile()
        try {
            files.forEach { (path, text) -> File(root, path).also { it.parentFile.mkdirs() }.writeText(text) }
            check(root)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun res(
        module: String,
        folder: String,
        vararg entries: String,
    ) = "$module/src/main/res/$folder/strings.xml" to xml(*entries)

    @Test
    fun `no folder with a qualifier that is no locale holds strings`() {
        // lint stops reporting MissingTranslation for every locale as soon as a values-night/strings.xml exists
        assertEquals(emptyList<String>(), nonLocaleStringDirs(valuesDirs()))
        val planted =
            mapOf(
                res("a", "values", string("k")),
                res("a", "values-night", string("k")),
                res("b", "values-v31", string("k")),
                "c/src/main/res/values-night/colors.xml" to xml("<color name=\"c\">#fff</color>"),
                "c/src/main/res/values-night/themes.xml" to xml("<style name=\"T\"/>"),
                res("c", "values-fr-night", string("k")),
            )
        withTree(planted) {
            assertEquals(listOf("a/values-night", "b/values-v31"), nonLocaleStringDirs(valuesDirs(it)).sorted())
        }
    }

    @Test
    fun `every module with strings ships the same locales`() {
        // lint checks MissingTranslation per module, the locale config merges the modules: one module without a
        // locale that another lists would show English in a language the picker offers
        val byModule = localesByModule(valuesDirs())
        assertTrue("app" in byModule && "shell" in byModule, "modules with strings: ${byModule.keys}")
        assertEquals(1, byModule.values.toSet().size, "locales per module: $byModule")
        val planted =
            mapOf(res("a", "values", string("k")), res("a", "values-fr", string("k")), res("b", "values", string("k")))
        withTree(planted) {
            assertEquals(mapOf("a" to setOf("fr"), "b" to emptySet()), localesByModule(valuesDirs(it)))
        }
    }

    @Test
    fun `every locale folder has the translatable keys of its module and no others`() {
        assertEquals(emptyList<String>(), catalogMismatches(valuesDirs()))
        val planted =
            mapOf(
                res("a", "values", string("k1"), string("k2"), string("code", "x", " translatable=\"false\"")),
                res("a", "values-fr", string("k1"), string("only_fr")),
                res("a", "values-de", string("k1"), string("k2")),
            )
        withTree(planted) {
            val expected = listOf("a/values-fr lacks [k2]", "a/values-fr has extra [only_fr]")
            assertEquals(expected, catalogMismatches(valuesDirs(it)))
        }
    }

    private fun folder(
        name: String,
        tag: String,
    ) = res("a", name, string("ui_locale_tag", tag))

    @Test
    fun `the locale tag string of each folder is the wire tag of its locale`() {
        val app = valuesDirs().single { it.module == "app" && it.sourceSet == "main" && it.name == "values" }
        assertNotNull(stringElements(app.dir)["ui_locale_tag"], "app/values has no ui_locale_tag")
        assertEquals(emptyList<String>(), wrongLocaleTags(valuesDirs(), unqualifiedLocale()))
        val planted =
            mapOf(
                folder("values", "en"),
                folder("values-de", "de"),
                folder("values-de-rAT", "de-AT"),
                folder("values-b+sr+Latn", "sr-Latn"),
                folder("values-en-rXA", "en"),
                folder("values-fr", "en"),
                folder("values-es", "es-ES"),
            )
        withTree(planted) {
            val wrong = wrongLocaleTags(valuesDirs(it), "en").map { message -> message.substringBefore(":") }
            assertEquals(listOf("a/values-es", "a/values-fr"), wrong.sorted())
        }
    }

    @Test
    fun `the unqualified locale is the locale of the default folder`() {
        val app = valuesDirs().single { it.module == "app" && it.sourceSet == "main" && it.name == "values" }
        assertEquals(unqualifiedLocale(), UiLocale.tag(emptyList()))
        assertEquals(unqualifiedLocale(), stringElements(app.dir)["ui_locale_tag"]?.textContent)
    }
}
