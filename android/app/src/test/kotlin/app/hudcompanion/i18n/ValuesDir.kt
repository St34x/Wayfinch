// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.i18n

import app.hudcompanion.sat.androidRoot
import app.hudcompanion.sat.children
import app.hudcompanion.sat.parseXml
import app.hudcompanion.sat.sourceFiles
import org.w3c.dom.Element
import java.io.File
import java.util.Locale

/** A `values*` resource folder of a shipped source set; [module] is its path under android/ before `/src/`. */
internal class ValuesDir(
    val module: String,
    val dir: File,
) {
    val name: String get() = dir.name

    /** `main`, `debug`, `release`, ...: the source set folder above `res/`. */
    val sourceSet: String get() = dir.parentFile.parentFile.name
}

private val notLocales = setOf("car")
private val languageQualifier = Regex("[a-z]{2,3}")
private val regionQualifier = Regex("r[A-Z]{2}")
private val stringTags = setOf("string", "plurals", "string-array")

/** `values-fr` is fr, `values-en-rGB` en-GB, `values-b+sr+Latn` sr-Latn; `values`, `values-night`, `values-v31` none */
internal fun localeOf(dir: String): String? {
    val qualifiers = dir.removePrefix("values-").split("-")
    val head = qualifiers.first()
    val region = qualifiers.getOrNull(1)?.takeIf { regionQualifier.matches(it) }?.removePrefix("r")
    return when {
        !dir.startsWith("values-") -> null
        head.startsWith("b+") -> head.removePrefix("b+").replace('+', '-')
        languageQualifier.matches(head) && head !in notLocales -> listOfNotNull(head, region).joinToString("-")
        else -> null
    }
}

internal fun unqualifiedLocale(root: File = androidRoot): String {
    val lines = File(root, "app/src/main/res/resources.properties").readLines()
    return lines.single { it.startsWith("unqualifiedResLocale=") }.removePrefix("unqualifiedResLocale=").trim()
}

/** Every `res/values*` folder with XML in it, in the main, debug and release source sets (not the test ones). */
internal fun valuesDirs(root: File = androidRoot): List<ValuesDir> =
    sourceFiles(root)
        .filter { it.extension == "xml" && it.parentFile.name.startsWith("values") }
        .map { it.parentFile }
        .distinct()
        .mapNotNull { dir ->
            val path = dir.relativeTo(root).invariantSeparatorsPath
            val sourceSet = path.substringAfter("/src/", "").substringBefore("/")
            val testSet = sourceSet.startsWith("test") || sourceSet.startsWith("androidTest")
            val shipped = sourceSet.isNotEmpty() && !testSet
            ValuesDir(path.substringBefore("/src/"), dir).takeIf { shipped && dir.parentFile.name == "res" }
        }.toList()

/** The string, plurals and string-array resources of [dir]: name to its element. */
internal fun stringElements(dir: File): Map<String, Element> =
    dir
        .listFiles { f -> f.extension == "xml" }
        .orEmpty()
        .flatMap { parseXml(it.readText()).documentElement.children() }
        .filter { it.tagName in stringTags }
        .associateBy { it.getAttribute("name") }

private fun translatableKeys(dir: File): Set<String> =
    stringElements(dir).filterValues { it.getAttribute("translatable") != "false" }.keys

/** Folders with a qualifier that is no locale (night, v31, land, ...) and strings in them. */
internal fun nonLocaleStringDirs(dirs: List<ValuesDir>): List<String> =
    dirs
        .filter { it.name != "values" && localeOf(it.name) == null && stringElements(it.dir).isNotEmpty() }
        .map { "${it.module}/${it.name}" }

/** The locale folders of each module that has strings, as locales; the unqualified folder adds none. */
internal fun localesByModule(dirs: List<ValuesDir>): Map<String, Set<String>> =
    dirs
        .filter { stringElements(it.dir).isNotEmpty() }
        .groupBy({ it.module }, { localeOf(it.name) })
        .mapValues { (_, locales) -> locales.filterNotNull().toSet() }

/** Per module and locale folder, the translatable keys of `values` that it lacks or that `values` does not have. */
internal fun catalogMismatches(dirs: List<ValuesDir>): List<String> =
    dirs.groupBy { it.module }.flatMap { (module, ofModule) ->
        val base = ofModule.filter { it.name == "values" }.flatMap { translatableKeys(it.dir) }.toSet()
        ofModule.filter { localeOf(it.name) != null }.flatMap { folder ->
            val keys = translatableKeys(folder.dir)
            listOfNotNull(
                (base - keys).takeIf { it.isNotEmpty() }?.let { "$module/${folder.name} lacks ${it.sorted()}" },
                (keys - base).takeIf { it.isNotEmpty() }?.let { "$module/${folder.name} has extra ${it.sorted()}" },
            )
        }
    }

/** `ui_locale_tag` of each folder that sets it must be the wire tag of the folder's locale (`values`: the default). */
internal fun wrongLocaleTags(
    dirs: List<ValuesDir>,
    unqualified: String,
): List<String> =
    dirs.mapNotNull { folder ->
        val actual = stringElements(folder.dir)["ui_locale_tag"]?.textContent?.trim() ?: return@mapNotNull null
        val locale = localeOf(folder.name)
        val expected = if (locale == null) unqualified else UiLocale.tag(listOf(Locale.forLanguageTag(locale)))
        val problem = "${folder.module}/${folder.name}: ui_locale_tag is '$actual', expected '$expected'"
        problem.takeIf { actual != expected }
    }
