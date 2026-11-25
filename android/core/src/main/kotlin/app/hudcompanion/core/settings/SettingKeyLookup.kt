// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

internal const val FILLER_WORDS = "voice.filler_words."
internal const val FACE_SLOTS = "face.slots."

/** The key behind a stored `voice.filler_words.<language>` name, or null. */
internal fun fillerWordsKey(name: String): SettingKey<List<String>>? =
    if (name.startsWith(FILLER_WORDS)) SettingKeys.fillerWords(name.removePrefix(FILLER_WORDS)) else null

/** The key behind a stored `face.slots.<pack id>` name, or null. */
internal fun faceSlotsKey(name: String): SettingKey<Map<String, String>>? =
    if (name.startsWith(FACE_SLOTS)) SettingKeys.faceSlots(name.removePrefix(FACE_SLOTS)) else null
