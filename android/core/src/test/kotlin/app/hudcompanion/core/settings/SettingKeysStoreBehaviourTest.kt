// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * How the settings store behaves around its keys: a clamped or refused write and its one log line, a stored text
 * that is no longer valid, what an observer hears, the filler words of a language, dashboard cards and face slots.
 * The key table, the defaults and the accepted values of each key are in [SettingKeysTest].
 */
class SettingKeysStoreBehaviourTest {
    @Test
    fun `an out-of-range or malformed value is clamped to the default with exactly one log line`() {
        val cases =
            listOf(
                "display.auto_off_s" to "7",
                "display.auto_off_s" to "ten",
                "dashboard.face_side" to "up",
                "dashboard.layout" to "wide",
                "talk.after_answer" to "always",
                "talk.follow_up_s" to "12",
                "display.clock_24h" to "yes",
                "units.metric" to "1",
                "face.pack" to "Bad Pack",
                "dashboard.cards" to "todo,Not An Id",
                "voice.follow_up_rearm" to "always",
                "voice.follow_up_rearm_delay_ms" to "-1",
            )
        cases.forEach { (name, text) ->
            val rig = Rig()
            val defaultText = rig.store.getText(name)
            assertEquals(SetOutcome.CLAMPED, rig.store.setText(name, text), name)
            assertEquals(listOf("settings clamped $name"), rig.log.lines, name)
            assertEquals(defaultText, rig.store.getText(name), name)
        }
    }

    @Test
    fun `the words he added for a language are empty by default and survive a restart as one key per language`() {
        val rig = Rig()
        val ru = requireNotNull(SettingKeys.fillerWords("ru"))
        val en = requireNotNull(SettingKeys.fillerWords("en"))
        assertEquals("voice.filler_words.ru", ru.name)
        assertEquals(emptyList<String>(), rig.store.get(ru))
        assertEquals("", rig.store.getText("voice.filler_words.ru"))
        assertEquals(SetOutcome.STORED, rig.store.set(ru, listOf("ну", "как бы", "э-э")))
        assertEquals(SetOutcome.STORED, rig.store.setText("voice.filler_words.en", "like,you know"))
        val restarted = Rig(rig.storage)
        assertEquals(listOf("ну", "как бы", "э-э"), restarted.store.get(ru))
        assertEquals(listOf("like", "you know"), restarted.store.get(en))
        assertEquals("ну,как бы,э-э", restarted.store.getText("voice.filler_words.ru"))
        assertEquals(emptyList<String>(), restarted.log.lines + rig.log.lines)
    }

    @Test
    fun `the roster tells absent from emptied, and a stored list keeps the unit mark of a seeded table line`() {
        // I-15b v4 (operator 2026-11-20 ~11:00), T7: an emptied roster survives a restart; absent = the marker
        val rig = Rig()
        val roster = SettingKeys.VOICE_FILLER_LANGUAGES_ROSTER
        assertEquals(listOf(SettingKeys.FILLER_ROSTER_UNSET), rig.store.get(roster))
        assertEquals(SetOutcome.STORED, rig.store.set(roster, emptyList()))
        assertEquals(emptyList<String>(), Rig(rig.storage).store.get(roster))
        val ru = requireNotNull(SettingKeys.fillerWords("ru"))
        assertEquals(SetOutcome.STORED, rig.store.set(ru, listOf("э", "мм @unit")))
        assertEquals(listOf("э", "мм @unit"), Rig(rig.storage).store.get(ru))
        assertEquals(null, SettingKeys.normalFillerWord("мм @unit"), "a word he types is never marked")
    }

    @Test
    fun `a stored list with one bad word reads as empty, and only a language code names a key`() {
        val rig = Rig()
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("voice.filler_words.ru", "ну,Not A Word!"))
        assertEquals(emptyList<String>(), rig.store.get(requireNotNull(SettingKeys.fillerWords("ru"))))
        assertEquals(listOf("settings clamped voice.filler_words.ru"), rig.log.lines)
        assertEquals(null, SettingKeys.fillerWords("Russian"))
        assertEquals(null, SettingKeys.fillerWords(""))
        assertEquals(SetOutcome.REFUSED, rig.store.setText("voice.filler_words.Russian", "ну"))
        assertEquals(SetOutcome.REFUSED, rig.store.setText("voice.filler_words", "ну"))
    }

    @Test
    fun `a filler word is trimmed, lower case and one space between words, or none`() {
        assertEquals("э-э", SettingKeys.normalFillerWord("  Э-Э "))
        assertEquals("как бы", SettingKeys.normalFillerWord("Как   бы"))
        assertEquals("y'know", SettingKeys.normalFillerWord("Y'know"))
        assertEquals("n’est-ce", SettingKeys.normalFillerWord("n’est-ce"))
        assertEquals("a b", SettingKeys.normalFillerWord("a\nb"), "a line break is a space")
        listOf("", "   ", "a,b", "ну!", "x/y", "#ну").forEach {
            assertEquals(null, SettingKeys.normalFillerWord(it), it)
        }
    }

    @Test
    fun `a log line holds the key and never the value`() {
        val rig = Rig()
        rig.store.setText("face.pack", "secret-value with spaces")
        rig.store.setText("not.a.key", "secret-value")
        assertEquals(listOf("settings clamped face.pack", "settings refused"), rig.log.lines)
    }

    @Test
    fun `an unknown key is refused, stored nowhere and read as null`() {
        val rig = Rig()
        val unknown = listOf("display.brightness_max", "foo", "", "display.auto_off_s ", "modules.weather.city")
        (unknown + listOf("face.slots.x", "FACE.P")).forEach { name ->
            assertEquals(SetOutcome.REFUSED, rig.store.setText(name, "1"), name)
            assertEquals(null, rig.store.getText(name), name)
        }
        assertEquals(true to 0, rig.storage.values.isEmpty() to rig.storage.writes)
    }

    @Test
    fun `a stored value that is no longer valid reads as the default and is logged once per text`() {
        val storage = MemStorage(mutableMapOf("display.auto_off_s" to "7", "dashboard.face_side" to "up"))
        val rig = Rig(storage)
        repeat(3) { assertEquals(10, rig.store.get(SettingKeys.AUTO_OFF_S)) }
        assertEquals(FaceSide.LEFT, rig.store.get(SettingKeys.FACE_SIDE))
        assertEquals(listOf("display.auto_off_s", "dashboard.face_side").map { "settings clamped $it" }, rig.log.lines)
        storage.values["display.auto_off_s"] = "8"
        rig.store.get(SettingKeys.AUTO_OFF_S)
        assertEquals(3, rig.log.lines.size, "a new bad text is a new line")
    }

    @Test
    fun `a change is announced once, and an unchanged or default-to-default write is not`() {
        val rig = Rig()
        val seen = mutableListOf<SettingChange>()
        val handle = rig.store.observe { seen += it }
        listOf(10, 30, 30).forEach { rig.store.set(SettingKeys.AUTO_OFF_S, it) }
        rig.store.setText("dashboard.face_side", "right")
        val heard = seen.map { it.name to it.text }
        assertEquals(listOf("display.auto_off_s" to "30", "dashboard.face_side" to "right"), heard)
        assertEquals(2, rig.storage.writes)
        handle.close()
        rig.store.set(SettingKeys.AUTO_OFF_S, 60)
        assertEquals(2, seen.size, "a closed observer hears nothing")
    }

    @Test
    fun `a clamped write is announced with the clamped value that was stored`() {
        val rig = Rig().also { it.store.set(SettingKeys.AUTO_OFF_S, 30) }
        val seen = mutableListOf<SettingChange>().also { list -> rig.store.observe { list += it } }
        rig.store.setText("display.auto_off_s", "7")
        assertEquals(listOf(SettingChange("display.auto_off_s", "10")), seen)
        assertEquals(10, rig.store.get(SettingKeys.AUTO_OFF_S))
    }

    @Test
    fun `repairing an invalid stored text with the value it already reads as is no change`() {
        val rig = Rig(MemStorage(mutableMapOf("display.auto_off_s" to "7")))
        val seen = mutableListOf<SettingChange>().also { list -> rig.store.observe { list += it } }
        assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.AUTO_OFF_S, 10))
        assertEquals("10", rig.storage.values["display.auto_off_s"], "the invalid text is replaced")
        assertEquals(emptyList<SettingChange>(), seen)
    }

    @Test
    fun `dashboard cards keep at most three distinct ids in order, and an empty list is a real value`() {
        val rig = Rig()
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("dashboard.cards", "a-card,b-card,c-card,d-card"))
        assertEquals(listOf("a-card", "b-card", "c-card"), rig.store.get(SettingKeys.DASHBOARD_CARDS))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("dashboard.cards", "a-card,a-card"))
        assertEquals(listOf("a-card"), rig.store.get(SettingKeys.DASHBOARD_CARDS))
        assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.DASHBOARD_CARDS, emptyList()))
        assertEquals(emptyList<String>(), Rig(rig.storage).store.get(SettingKeys.DASHBOARD_CARDS))
    }

    @Test
    fun `face slots are a map of at most four entries per pack id`() {
        val rig = Rig()
        val key = checkNotNull(SettingKeys.faceSlots("dotmatrix"))
        assertEquals("face.slots.dotmatrix", key.name)
        assertEquals(emptyMap<String, String>(), rig.store.get(key))
        val slots = mapOf("w2" to "none", "w1" to "battery.glasses")
        assertEquals(SetOutcome.STORED, rig.store.set(key, slots))
        assertEquals("w1=battery.glasses,w2=none", rig.store.getText("face.slots.dotmatrix"))
        assertEquals(slots, Rig(rig.storage).store.get(key))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText(key.name, "a=none,b=none,c=none,d=none,e=none"))
        assertEquals(4, rig.store.get(key).size)
        assertEquals(SetOutcome.CLAMPED, rig.store.setText(key.name, "w1=none,w1=battery"))
        assertEquals(emptyMap<String, String>(), rig.store.get(key))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText(key.name, "w1"))
    }

    @Test
    fun `face slots are keyed by a pack id, user packs included, and nothing else`() {
        assertEquals("face.slots.user.my-face", SettingKeys.faceSlots("user.my-face")?.name)
        val bad = listOf("", "ab", "My Face", "user.", "a/b", "x".repeat(33))
        bad.forEach { assertEquals(null, SettingKeys.faceSlots(it), it) }
        assertEquals(SetOutcome.REFUSED, Rig().store.setText("face.slots.", "w1=none"))
    }
}
