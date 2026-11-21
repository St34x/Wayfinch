// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/**
 * The payload check of the dashboard-widget rows (T1.457, spec widget-v1 section 6; WIDGET-HIDE-EMPTY), in the
 * [MicRow] / [NativeAiRow] pattern: the variable values are read (the magic, for the reply also the package id, for
 * the list the uid and title of each item), the frame is built again by [WidgetFrames] and only a byte-equal payload
 * passes. On `0x01` command 2: exactly the prelude, or the settings frame for a magic 0..255, 12 or 24 h and Celsius or
 * Fahrenheit, whose widget order holds known types (1..5) without repeats and whose count is the order's length (0..5;
 * every other byte fixed), or (WEATHER-PHONE) the weather push for a magic 0..255, unit 1 or 2, WeatherType 0..16, a
 * whole-degree temperature of -100..100 and an update time of 0..[WidgetFrames.MAX_UPDATE_MS]; on `0x01`
 * command 4: exactly `{1:4, 2:m, 5:{1:p, 2:0}}`; on `0x0C` command 2: a FULL_UPDATE of 1 to 20 items with distinct uids
 * and titles of 1 to 200 UTF-8 bytes, for a magic 0..255. Everything else on both services is denied (the driver's own
 * settings, its `[1,3,2,2]` push, its calendar clear, the news reset, the empty FULL_UPDATE, ADD / MODIFY / DELETE,
 * `0x0C` commands 1 and 3); no other service is touched.
 */
@Suppress("TooManyFunctions") // reason: one reader per admitted frame (settings, list, ack, weather) and its fields
internal object WidgetRow {
    private const val MAX_MAGIC = 255L
    private const val ACK_FIELDS = 3
    private const val ACK_BODY = 5
    private const val LIST_BODY = 4
    private const val DISPLAY = 2
    private const val ORDER = 5
    private const val ITEM = 3
    private const val UID = 1
    private const val TITLE = 5
    private const val FLOAT_TAG: Byte = 0x0D // field 1, wire type 5
    private const val FLOAT_END = 5
    private const val BYTE_MASK = 0xFF
    private val UNITS = WidgetFrames.CELSIUS.toLong()..WidgetFrames.FAHRENHEIT.toLong()
    private val TYPES = 0L..WidgetFrames.MAX_WEATHER_TYPE
    private val CELSIUS = -WidgetFrames.MAX_CELSIUS..WidgetFrames.MAX_CELSIUS

    @Suppress("MagicNumber") // reason: the field numbers of the reference's weather message (4 -> 3 -> 1 -> 1)
    private val WEATHER_PATH = listOf(4, 3, 1, 1)

    /** The commands of `0x01`: Dashboard_Receive and APP_RECEIVE. */
    val DASHBOARD_COMMANDS: Set<Int> = setOf(WidgetFrames.RECEIVE, WidgetFrames.APP_RECEIVE)

    /** The command of `0x0C`: MULT_ITEMS. */
    val QUICKLIST_COMMANDS: Set<Int> = setOf(WidgetFrames.RECEIVE)

    /** True unless [serviceId] is `0x01` or `0x0C` and [payload] is not exactly one of the frames above. */
    fun admits(
        serviceId: Int,
        command: Int,
        payload: ByteArray,
    ): Boolean =
        when (serviceId) {
            WidgetFrames.DASHBOARD -> dashboard(command, payload)
            WidgetFrames.QUICKLIST -> command == WidgetFrames.RECEIVE && isList(payload)
            else -> true
        }

    private fun dashboard(
        command: Int,
        payload: ByteArray,
    ): Boolean =
        when (command) {
            WidgetFrames.RECEIVE -> {
                payload.contentEquals(WidgetFrames.prelude()) || isSettings(payload) || isWeather(payload)
            }

            WidgetFrames.APP_RECEIVE -> {
                isAck(payload)
            }

            else -> {
                false
            }
        }

    /**
     * The weather push (WEATHER-PHONE): a magic 0..255, unit 1 or 2, WeatherType 0..16, a whole-degree float of
     * -100..100 and an update time of 0..[WidgetFrames.MAX_UPDATE_MS] are read; only the frame [WidgetFrames.weather]
     * builds from them, byte for byte, passes.
     */
    private fun isWeather(payload: ByteArray): Boolean {
        val magic = magic(payload)
        val read = weatherOf(nested(payload, WEATHER_PATH)) ?: return false
        return magic != null && payload.contentEquals(WidgetFrames.weather(magic, read.first, read.second))
    }

    /** The value and the unit of a weather status `0D <float LE> 10 u 18 t 20 ms ...` within range, else null. */
    @Suppress("ReturnCount", "MagicNumber") // reason: one exit per missing field; 3 and 4 are its field numbers
    private fun weatherOf(status: ByteArray?): Pair<DashWeather, Int>? {
        if (status == null || status.size < FLOAT_END || status[0] != FLOAT_TAG) return null
        val bits = (1 until FLOAT_END).sumOf { (status[it].toInt() and BYTE_MASK) shl (Byte.SIZE_BITS * (it - 1)) }
        val degrees = Float.fromBits(bits)
        val celsius = degrees.toInt().takeIf { it.toFloat() == degrees && it in CELSIUS } ?: return null
        val rest = ProtoFields.read(status.copyOfRange(FLOAT_END, status.size)) ?: return null
        val unit = rest.firstOrNull { it.isVarint(2) }?.value?.takeIf { it in UNITS } ?: return null
        val type = rest.firstOrNull { it.isVarint(3) }?.value?.takeIf { it in TYPES } ?: return null
        val time = rest.firstOrNull { it.isVarint(4) }?.value?.takeIf { it in 0..WidgetFrames.MAX_UPDATE_MS }
        return DashWeather(celsius, type.toInt(), time ?: return null) to unit.toInt()
    }

    /** The bytes of the one field [path] names at each level (4 -> 3 -> 1 -> 1 for the weather status), or null. */
    private fun nested(
        payload: ByteArray,
        path: List<Int>,
    ): ByteArray? =
        path.fold(payload as ByteArray?) { message, number ->
            message?.let { ProtoFields.read(it) }?.singleOrNull { it.number == number && it.bytes != null }?.bytes
        }

    /** The field-2 varint of [payload] when it is a magic 0..255, else null. */
    private fun magic(payload: ByteArray): Long? =
        ProtoFields
            .read(payload)
            ?.getOrNull(1)
            ?.takeIf { it.isVarint(2) && it.value in 0L..MAX_MAGIC }
            ?.value

    private fun isSettings(payload: ByteArray): Boolean {
        val magic = magic(payload)
        val order = orderOf(payload)
        val known = order != null && order.all { it in WidgetFrames.WIDGET_TYPES } && order.toSet().size == order.size
        val halfDays = listOf(WidgetFrames.TWENTY_FOUR_HOUR, WidgetFrames.TWELVE_HOUR)
        val units = listOf(WidgetFrames.CELSIUS, WidgetFrames.FAHRENHEIT)
        return magic != null &&
            known &&
            halfDays.any { h ->
                units.any { u -> payload.contentEquals(WidgetFrames.settings(magic, h, u, order.orEmpty())) }
            }
    }

    /** The widget order (packed field 5 of `4.2`, one byte per type), empty when absent; null when unreadable. */
    private fun orderOf(payload: ByteArray): List<Int>? {
        val display = sub(payload, LIST_BODY)?.let { sub(it, DISPLAY) }?.let(ProtoFields::read)
        val order = display?.firstOrNull { it.number == ORDER }
        return display?.let { order?.bytes?.map { it.toInt() }.orEmpty() }
    }

    /** The items' uids and titles are read, then the list built from them must equal [payload] byte for byte. */
    private fun isList(payload: ByteArray): Boolean {
        val magic = magic(payload) ?: return false
        val entries = entriesOf(payload)
        val distinct = entries != null && entries.isNotEmpty() && entries.distinctBy { it.uid }.size == entries.size
        return distinct && payload.contentEquals(WidgetFrames.list(magic, entries.orEmpty()))
    }

    /** The uid and title (its bytes before the last `00`) of each item of field 4, or null when one is unreadable. */
    private fun entriesOf(payload: ByteArray): List<WidgetEntry>? {
        val items = sub(payload, LIST_BODY)?.let(ProtoFields::read)?.filter { it.number == ITEM }
        val entries = items?.map { item -> item.bytes?.let(::entryOf) }
        return entries?.takeIf { list -> list.all { it != null } }?.filterNotNull()
    }

    private fun entryOf(item: ByteArray): WidgetEntry? {
        val fields = ProtoFields.read(item) ?: return null
        val uid = fields.firstOrNull { it.isVarint(UID) }?.value
        val text = fields.firstOrNull { it.number == TITLE }?.bytes?.takeIf { it.size > 1 && it.last() == 0.toByte() }
        val title = text?.let { String(it, 0, it.size - 1, Charsets.UTF_8) }
        return if (uid != null && uid > 0 && title != null) WidgetEntry(uid, title) else null
    }

    /** Fields 1, 2 and 5 only, 5 holding `{1:p, 2:0}`; then byte equality with the reply built for its m and p. */
    private fun isAck(payload: ByteArray): Boolean {
        val fields = ProtoFields.read(payload)?.takeIf { it.size == ACK_FIELDS && it[1].isVarint(2) }
        val body = fields?.get(2)?.takeIf { it.number == ACK_BODY }?.bytes
        val packageId = body?.let(::packageOf)
        val magic = fields?.get(1)?.value
        return packageId != null && magic != null && payload.contentEquals(WidgetFrames.ack4(magic, packageId))
    }

    /** The package id of a reply body `{1:p, 2:v}` (v is checked by the byte equality), or null. */
    private fun packageOf(body: ByteArray): Long? =
        ProtoFields
            .read(body)
            ?.takeIf { it.size == 2 && it[0].isVarint(1) && it[1].isVarint(2) }
            ?.get(0)
            ?.value
}

/** The length-delimited field [number] of [message], or null. */
private fun sub(
    message: ByteArray,
    number: Int,
): ByteArray? = ProtoFields.read(message)?.firstOrNull { it.number == number }?.bytes
