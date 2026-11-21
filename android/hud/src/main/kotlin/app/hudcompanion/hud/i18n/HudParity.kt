// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

/**
 * The parity check of a translated catalog against the source catalog: the same ids of the same kind, the same
 * placeholders, every plural quantity the language's [PluralRules] row needs and none it does not use. An empty list
 * means the translation is complete. A partial catalog still works at run time (missing ids read from `en`); this
 * check is what makes the gap a failing test.
 */
public object HudParity {
    private val placeholder = Regex("""%(?:(\d+)\$)?([sd])""")

    /** What is wrong with [other] compared with [base], one line per finding; empty when nothing is. */
    public fun issues(
        base: HudCatalog,
        other: HudCatalog,
    ): List<String> {
        val tag = other.locale
        val source = base.own.entries
        val target = other.own.entries
        val found = ArrayList<String>()
        if (!PluralRules.supports(tag)) found += "$tag: no plural rule row"
        val missing = (source.keys - target.keys).sorted()
        found += missing.map { "$tag: missing id $it (reads from ${base.locale})" }
        val extra = (target.keys - source.keys).sorted()
        found += extra.map { "$tag: id $it is not in ${base.locale}" }
        for (id in source.keys.intersect(target.keys).sorted()) {
            found += entryIssues("$tag: $id", source.getValue(id), target.getValue(id))
        }
        return found
    }

    // [label] is "<locale>: <id>"; the language is the part before the colon.
    private fun entryIssues(
        label: String,
        base: HudEntry,
        other: HudEntry,
    ): List<String> =
        when {
            base is HudEntry.Text && other is HudEntry.Text -> textIssues(label, base, other)
            base is HudEntry.Plural && other is HudEntry.Plural -> pluralIssues(label, base, other)
            else -> listOf("$label is a different kind of entry than in the source")
        }

    private fun textIssues(
        label: String,
        base: HudEntry.Text,
        other: HudEntry.Text,
    ): List<String> = listOfNotNull(placeholderIssue(label, base.value, other.value, exact = true))

    private fun pluralIssues(
        label: String,
        base: HudEntry.Plural,
        other: HudEntry.Plural,
    ): List<String> {
        val needed = PluralRules.categories(label.substringBefore(':')).orEmpty()
        val missing = (needed - other.forms.keys).map { "$label lacks quantity ${it.quantity}" }
        val unused = (other.forms.keys - needed).map { "$label has quantity ${it.quantity}, not used by the language" }
        val source = base.forms.getValue(PluralCategory.OTHER)
        val marks =
            other.forms.mapNotNull { (category, text) ->
                placeholderIssue("$label/${category.quantity}", source, text, category == PluralCategory.OTHER)
            }
        return missing + unused + marks
    }

    // exact: the same placeholders; otherwise a form may leave some out ("One task") but add none.
    private fun placeholderIssue(
        label: String,
        base: String,
        other: String,
        exact: Boolean,
    ): String? {
        val want = placeholders(base)
        val have = placeholders(other)
        val bad = if (exact) have != want else !want.containsAll(have)
        return if (bad) "$label has placeholders $have, the source has $want" else null
    }

    // "%s" counts as the next position, "%2$s" as position 2; "%%" is not a placeholder.
    private fun placeholders(text: String): Set<String> {
        var next = 1
        val found = placeholder.findAll(text.replace("%%", ""))
        return found.map { it.groupValues[1].ifEmpty { (next++).toString() } + "$" + it.groupValues[2] }.toSortedSet()
    }
}
