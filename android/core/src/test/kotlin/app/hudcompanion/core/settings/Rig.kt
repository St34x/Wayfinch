// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

class MemStorage(
    val values: MutableMap<String, String> = mutableMapOf(),
) : SettingsStorage {
    var writes = 0

    override fun read(name: String): String? = values[name]

    override fun write(
        name: String,
        text: String,
    ) {
        writes++
        values[name] = text
    }
}

class LogRecorder : SettingsLog {
    val lines = mutableListOf<String>()

    override fun line(text: String) {
        lines += text
    }
}

/** One store over [storage]: a new [Rig] over the same storage is a restart of the app. */
class Rig(
    val storage: MemStorage = MemStorage(),
    schemas: Map<String, ModuleSettingsSchema> = emptyMap(),
) {
    val log = LogRecorder()
    val store = SettingsStore(storage, log) { schemas[it] }
}
