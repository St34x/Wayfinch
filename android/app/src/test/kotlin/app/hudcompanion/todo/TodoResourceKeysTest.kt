// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import app.hudcompanion.R
import app.hudcompanion.modules.todo.TODO_MANIFEST
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** REV R8: every resource key of the `todo` manifest resolves in the app. */
class TodoResourceKeysTest {
    private val manifest = TODO_MANIFEST

    private val stringKeys: List<String> =
        listOfNotNull(manifest.nameKey, manifest.summaryKey) +
            manifest.readReasonKeys.values +
            manifest.glances.map { it.nameKey } +
            listOfNotNull(manifest.widget?.nameKey)

    private fun fieldOf(
        type: Class<*>,
        key: String,
    ): Boolean = runCatching { type.getField(key) }.isSuccess

    @Test
    fun `all seven keys of the manifest resolve to an app resource`() {
        assertEquals(7, stringKeys.size + 1, "the manifest's key set changed: $stringKeys")
        val missing = stringKeys.filterNot { fieldOf(R.string::class.java, it) }
        assertEquals(emptyList<String>(), missing)
        assertTrue(fieldOf(R.drawable::class.java, manifest.iconKey), manifest.iconKey)
    }
}
