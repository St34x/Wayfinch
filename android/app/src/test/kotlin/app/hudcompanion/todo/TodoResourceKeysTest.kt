// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import app.hudcompanion.R
import app.hudcompanion.modules.todo.TODO_MANIFEST
import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** REV R8: every resource key of the `todo` manifest resolves in the app; the privacy note names the next alarm. */
class TodoResourceKeysTest {
    private val manifest = TODO_MANIFEST

    private val stringKeys: List<String> =
        listOfNotNull(manifest.nameKey, manifest.summaryKey, manifest.privacyNoteKey) +
            manifest.readReasonKeys.values +
            manifest.glances.map { it.nameKey } +
            listOfNotNull(manifest.widget?.nameKey)

    private fun fieldOf(
        type: Class<*>,
        key: String,
    ): Boolean = runCatching { type.getField(key) }.isSuccess

    @Test
    fun `all eight keys of the manifest resolve to an app resource`() {
        assertEquals(8, stringKeys.size + 1, "the manifest's key set changed: $stringKeys")
        val missing = stringKeys.filterNot { fieldOf(R.string::class.java, it) }
        assertEquals(emptyList<String>(), missing)
        assertTrue(fieldOf(R.drawable::class.java, manifest.iconKey), manifest.iconKey)
    }

    @Test
    fun `the privacy note names the next alarm and the local store`() {
        val xml = File(androidRoot, "app/src/main/res/values/strings_todo.xml").readText()
        val note = Regex("<string name=\"module_todo_privacy\">([^<]*)</string>").find(xml)?.groupValues?.get(1)
        val text = checkNotNull(note) { "module_todo_privacy missing" }
        assertTrue(text.contains("next alarm"), text)
        assertTrue(text.contains("stay on this phone"), text)
    }
}
