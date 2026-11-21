// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/**
 * The tick report of the quick list (glasses -> phone on `0x0C`): command 1 ITEM `{1:1, 2:m, 3:item}` or command 2
 * MULT_ITEMS `{1:2, 2:m, 4:{3:item*}}`, item `{1 uid, 3 isCompleted, ...}` (even-g2-protocol
 * `apps/quicklist.py:175-197`, open-g2-hub `lib/hub/features.dart:593-598`). Both are status updates only: the glasses
 * never add, delete or reorder.
 */
internal object WidgetTicks {
    private const val ITEM = 1
    private const val MULT_ITEMS = 2
    private const val ITEM_FIELD = 3
    private const val MULT_FIELD = 4
    private const val UID = 1
    private const val COMPLETED = 3

    /** The uids [payload] reports ticked done (isCompleted 1), in its order; empty for anything else or a bad frame. */
    fun completed(payload: ByteArray): List<Long> {
        val fields = ProtoFields.read(payload) ?: return emptyList()
        val items =
            when (fields.firstOrNull { it.isVarint(1) }?.value) {
                ITEM.toLong() -> fields.filter { it.number == ITEM_FIELD }.mapNotNull { it.bytes }.take(1)
                MULT_ITEMS.toLong() -> multItems(fields)
                else -> emptyList()
            }
        return items.mapNotNull(::doneUid)
    }

    private fun multItems(fields: List<ProtoField>): List<ByteArray> {
        val body = fields.firstOrNull { it.number == MULT_FIELD }?.bytes ?: return emptyList()
        val items = ProtoFields.read(body).orEmpty().filter { it.number == ITEM_FIELD }
        return items.mapNotNull { it.bytes }
    }

    private fun doneUid(item: ByteArray): Long? {
        val fields = ProtoFields.read(item) ?: return null
        val uid = fields.firstOrNull { it.isVarint(UID) }?.value
        val done = fields.firstOrNull { it.isVarint(COMPLETED) }?.value == 1L
        return uid?.takeIf { done && it > 0 }
    }
}
