// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver.sgcs

import java.lang.reflect.InvocationTargetException

/**
 * The vendored driver's private readers of glasses notifications (`ProtobufReader` and `G2ReceiveManager` in
 * `G2.kt`), reached by reflection, plus the decisions of the touch path built on them: `handleNotifyData` (service
 * 0xE0), `handleEvenHubResponse` (command 2, field 13) and `handleTouchEvent` (SysEvent field 3, type 1, source 2).
 * The readers are the real code; the three decisions are a replica that names the event the driver would send.
 */
internal object DriverReaders {
    private val readerClass = Class.forName("app.hudcompanion.g2driver.sgcs.ProtobufReader")
    private val readerInit = readerClass.getDeclaredConstructor(ByteArray::class.java).apply { isAccessible = true }
    private val parseFields = readerClass.getDeclaredMethod("parseFields").apply { isAccessible = true }
    private val readBytes = readerClass.getDeclaredMethod("readBytes").apply { isAccessible = true }
    private val receiverClass = Class.forName("app.hudcompanion.g2driver.sgcs.G2ReceiveManager")
    private val handlePacket =
        receiverClass
            .getDeclaredMethod("handlePacket", ByteArray::class.java, String::class.java)
            .apply { isAccessible = true }

    private const val HUB = 0xE0
    private const val OS_NOTIFY_EVENT_TO_APP = 2
    private const val DEV_EVENT = 13
    private const val SYS_EVENT = 3
    private const val MAX_DEPTH = 4

    /** A touch event as the driver would send it: the SysEvent type (field 1, CLICK when absent) and source. */
    data class Touch(
        val type: Int,
        val source: Int?,
    )

    fun fields(payload: ByteArray): Map<*, *> =
        unwrap { parseFields.invoke(readerInit.newInstance(payload)) as Map<*, *> }

    fun readBytes(data: ByteArray): ByteArray? = unwrap { readBytes.invoke(readerInit.newInstance(data)) as ByteArray? }

    fun newReceiver(): Any = receiverClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()

    /** `G2ReceiveManager.handlePacket(frame, "R")`: the service id and the whole payload, or null. */
    fun packet(
        receiver: Any,
        frame: ByteArray,
    ): Pair<*, *>? = unwrap { handlePacket.invoke(receiver, frame, "R") as Pair<*, *>? }

    /** One notification from the right arm through the transport and the touch path. */
    fun notify(
        receiver: Any,
        frame: ByteArray,
    ): Touch? {
        val result = packet(receiver, frame) ?: return null
        val service = (result.first as Byte).toInt() and 0xFF
        return if (service == HUB) touch(result.second as ByteArray) else null
    }

    /** The EvenHub payload through `handleEvenHubResponse` and `handleTouchEvent` (debounce left out). */
    fun touch(payload: ByteArray): Touch? {
        val hub = fields(payload)
        val devEvent = hub[DEV_EVENT].takeIf { hub[1] == OS_NOTIFY_EVENT_TO_APP } as? ByteArray
        val sys = devEvent?.let { fields(it)[SYS_EVENT] } as? ByteArray ?: return null
        val sysFields = fields(sys)
        return Touch(sysFields[1] as? Int ?: 0, sysFields[2] as? Int)
    }

    /** Every length-delimited field read as a nested message, as deep as the driver's handlers go and one more. */
    fun walk(
        payload: ByteArray,
        depth: Int = 0,
    ): Int {
        if (depth == MAX_DEPTH) return 0
        val fields = fields(payload)
        return fields.size + fields.values.filterIsInstance<ByteArray>().sumOf { walk(it, depth + 1) }
    }

    private inline fun <T> unwrap(call: () -> T): T =
        try {
            call()
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
}
