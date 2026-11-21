// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

/** An ordered list of ids, written `a,b,c`: at most [max] entries; one id that does not match [item] is the default. */
internal class IdListCodec(
    private val item: Regex,
    private val max: Int,
    override val default: List<String>,
) : SettingCodec<List<String>> {
    override fun parse(text: String): Parsed<List<String>> {
        val ids = if (text.isEmpty()) emptyList() else text.split(',')
        if (!ids.all { item.matches(it) }) return Parsed(default, false)
        val kept = ids.distinct().take(max)
        return Parsed(kept, kept.size == ids.size)
    }

    override fun format(value: List<String>): String = value.joinToString(",")
}

/** A map of slot id to glance kind, written `w1=battery,w2=none` in slot order: at most [max] entries. */
internal class SlotMapCodec(
    private val slot: Regex,
    private val kind: Regex,
    private val max: Int,
) : SettingCodec<Map<String, String>> {
    override val default: Map<String, String> = emptyMap()

    override fun parse(text: String): Parsed<Map<String, String>> {
        val pairs = if (text.isEmpty()) emptyList() else text.split(',').map { it.split('=') }
        val valid = pairs.all { it.size == 2 && slot.matches(it[0]) && kind.matches(it[1]) }
        if (!valid || pairs.map { it[0] }.distinct().size != pairs.size) return Parsed(default, false)
        val kept = pairs.take(max).associate { it[0] to it[1] }
        return Parsed(kept, kept.size == pairs.size)
    }

    override fun format(value: Map<String, String>): String =
        value.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }
}
