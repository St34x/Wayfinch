// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/**
 * The frames of the dashboard-widget experiment (T1.457, spec widget-v1 section 3), byte-exact payloads; the driver
 * adds the `AA 21` envelope. Every field is written even when 0 (the vendor prelude does). The magic is injected:
 * the prelude has its fixed [PRELUDE_MAGIC], the settings and the list take the driver's next magic, the reply to an
 * inbound `0x01` command 3 takes the magic and package id of that frame.
 */
@Suppress("MagicNumber") // the numbers are the field numbers and values of the frame layouts of the spec
internal object WidgetFrames {
    const val DASHBOARD = 0x01
    const val QUICKLIST = 0x0C
    const val HUB = 0xE0
    const val RECEIVE = 2 // Dashboard_Receive on 0x01, MULT_ITEMS on 0x0C
    const val RESPOND = 3 // glasses -> app on 0x01
    const val APP_RECEIVE = 4 // our answer to a RESPOND
    const val PRELUDE_MAGIC = 156L
    const val TITLE = "Wayfinch widget OK"
    const val TWELVE_HOUR = 1
    const val TWENTY_FOUR_HOUR = 0
    const val CELSIUS = 1
    const val FAHRENHEIT = 2

    /** The widget type of the quick list (Reminders) in the dashboard widget order. */
    const val REMINDERS = 4

    /** The known widget types: 1 News, 2 Stock, 3 Schedule, 4 Reminders, 5 Health (`widgets/dashboard.py:199-204`). */
    val WIDGET_TYPES: List<Int> = listOf(1, 2, 3, REMINDERS, 5)

    /** At most 20 items per list frame (even-g2-protocol `apps/quicklist.py:14-15, 100`), a protocol limit. */
    private const val MAX_ITEMS = 20

    /** A title is cut at 200 UTF-8 bytes on a character boundary (`apps/quicklist.py:99, 106-110`). */
    private const val TITLE_MAX_BYTES = 200

    /** The last vendor WeatherType (16 NIGHT; research `weather-glasses-frame.md`). */
    const val MAX_WEATHER_TYPE = 16L

    /** The temperature the guard admits: the protocol's own bound of `weather.current.temp_c` (-100..100 Celsius). */
    const val MAX_CELSIUS = 100

    /** The latest update time the guard admits, epoch ms: 2100-01-01T00:00:00Z (the phone sends its clock now). */
    const val MAX_UPDATE_MS = 4_102_444_800_000L

    /** F-PRE: `{1:2, 2:156, 4:{3:{2:{2:{1:0, 2:0}}}}}`, an empty stock widget, 17 bytes. */
    fun prelude(): ByteArray {
        val stock = ProtoWriter().always(1, 0).always(2, 0).bytes()
        val widgets = ProtoWriter().message(2, ProtoWriter().message(2, stock).bytes()).bytes()
        return head(RECEIVE, PRELUDE_MAGIC).message(4, ProtoWriter().message(3, widgets).bytes()).bytes()
    }

    /**
     * F-SET: the display settings, status count 3 order `[1,2,3]`, display mode 4; [halfDay] 0 = 24 h, 1 = 12 h;
     * [unit] 1 = Celsius, 2 = Fahrenheit; [order] the widget types in their order, count = its size, the packed order
     * field left out when it is empty (even-g2-protocol `widgets/dashboard.py:254-269`). Order `[4]`: 26 bytes at a
     * magic < 128; order `[]`: count 0, F-SET-NONE of the research `widget-empty-state-references.md:85-86`, 23 bytes.
     */
    fun settings(
        magic: Long,
        halfDay: Int,
        unit: Int,
        order: List<Int> = listOf(REMINDERS),
    ): ByteArray {
        val display =
            ProtoWriter()
                .always(1, 4)
                .always(2, 3)
                .message(3, byteArrayOf(1, 2, 3))
                .always(4, order.size.toLong())
                .message(5, ByteArray(order.size) { order[it].toByte() })
                .always(6, halfDay.toLong())
                .always(7, unit.toLong())
                .bytes()
        return head(RECEIVE, magic).message(4, ProtoWriter().message(2, display).bytes()).bytes()
    }

    /** F-SET for [twelveHour] and [metric] (the app's clock and unit settings); [order] as above. */
    fun settings(
        magic: Long,
        twelveHour: Boolean,
        metric: Boolean,
        order: List<Int> = listOf(REMINDERS),
    ): ByteArray =
        settings(
            magic,
            if (twelveHour) TWELVE_HOUR else TWENTY_FOUR_HOUR,
            if (metric) CELSIUS else FAHRENHEIT,
            order,
        )

    /**
     * F-LIST: a FULL_UPDATE of the quick list with the first [MAX_ITEMS] of [entries] in their order (index 0..N-1),
     * each with its uid, not completed, no reminder (timestamp 0, tsType 2) and its title as UTF-8 cut at
     * [TITLE_MAX_BYTES] plus `00` (even-g2-protocol `apps/quicklist.py:106-123, 126-134`).
     */
    fun list(
        magic: Long,
        entries: List<WidgetEntry> = listOf(WidgetEntries.TEST),
    ): ByteArray {
        val sent = entries.take(MAX_ITEMS)
        val items = ProtoWriter().always(1, 1).always(2, sent.size.toLong())
        sent.forEachIndexed { index, entry -> items.message(3, item(entry, index)) }
        return head(RECEIVE, magic).message(4, items.bytes()).bytes()
    }

    /** F-ACK4: `{1:4, 2:<its magic>, 5:{1:<its package id>, 2:0}}`, the answer to an inbound command 3. */
    fun ack4(
        magic: Long,
        packageId: Long,
    ): ByteArray = head(APP_RECEIVE, magic).message(5, ProtoWriter().always(1, packageId).always(2, 0).bytes()).bytes()

    private fun item(
        entry: WidgetEntry,
        index: Int,
    ): ByteArray =
        ProtoWriter()
            .always(1, entry.uid)
            .always(2, index.toLong())
            .always(3, 0)
            .always(4, 0)
            .message(5, titleBytes(entry.title) + 0.toByte(), keepEmpty = true)
            .always(7, 2)
            .bytes()

    /** [title] as UTF-8, cut at [TITLE_MAX_BYTES] without splitting a character. */
    private fun titleBytes(title: String): ByteArray {
        val all = title.toByteArray(Charsets.UTF_8)
        if (all.size <= TITLE_MAX_BYTES) return all
        var end = TITLE_MAX_BYTES
        while (end > 0 && (all[end].toInt() and 0xC0) == 0x80) end--
        return all.copyOf(end)
    }

    /**
     * F-WEATHER (WEATHER-PHONE; research `weather-glasses-frame.md`): the vendor's weather status push, byte for byte
     * as the reference encoder writes it with no strings (even-g2-protocol `widgets/dashboard.py:360-378, 621-636`,
     * open-g2-hub `lib/protocol/dashboard.dart:115-135, 231-252`): `{1:2, 2:m, 4:{3:{1:{1:{1:<float °C>, 2:unit,
     * 3:type, 4:<update ms>, 6:0, 8:0}}}}}`, packageId unset. [celsius] whole degrees Celsius (the glasses convert for
     * [unit] 2 = Fahrenheit), [type] the WeatherType icon id 0..16, [updateMs] epoch ms.
     */
    fun weather(
        magic: Long,
        value: DashWeather,
        unit: Int,
    ): ByteArray {
        val status =
            ProtoWriter()
                .float32(1, value.celsius.toFloat())
                .always(2, unit.toLong())
                .always(3, value.type.toLong())
                .always(4, value.updateMs)
                .always(6, 0)
                .always(8, 0)
                .bytes()
        val content = ProtoWriter().message(1, ProtoWriter().message(1, status).bytes()).bytes()
        return head(RECEIVE, magic).message(4, ProtoWriter().message(3, content).bytes()).bytes()
    }

    private fun head(
        command: Int,
        magic: Long,
    ): ProtoWriter = ProtoWriter().always(1, command.toLong()).always(2, magic)
}
