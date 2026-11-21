// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver.sgcs

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * The upstream file service (Mentra `EvenFileService.kt:55-77`): START, then DATA with the file bytes on `0xC5`, then
 * RESULT_CHECK, each phase only after the 2-byte `[cid][status]` ack of the one before; a failed phase ends the
 * transfer; an ack timeout asks for a reconnect, because the ack carries no transaction id.
 */
class FileServiceTransferTest {
    private val file = "{\"android_notification\":{}}".toByteArray(Charsets.UTF_8)

    /** A fake glasses side: records every send and answers each phase's last frame with [status] of that phase. */
    private class Glasses(
        private val status: Map<Int, Int> = emptyMap(),
        private val silent: Boolean = false,
    ) {
        val sent = mutableListOf<Pair<Int, ByteArray>>()
        lateinit var service: EvenFileService

        fun send(
            service: Byte,
            payload: ByteArray,
        ) {
            sent += (service.toInt() and 0xFF) to payload
            val cid =
                when {
                    service == 0xC5.toByte() -> FileService.CID_SEND_DATA

                    // DATA is acked after the file bytes, not after its own command
                    payload[0].toInt() == FileService.CID_SEND_DATA -> return

                    else -> payload[0].toInt()
                }
            if (!silent) this.service.acceptAck(byteArrayOf(cid.toByte(), (status[cid] ?: 0).toByte()))
        }
    }

    private fun service(
        glasses: Glasses,
        timeoutMs: Long = 15_000,
    ) = EvenFileService(timeoutMs) { s, p -> glasses.send(s, p) }.also { glasses.service = it }

    private fun transfer(service: EvenFileService): Int =
        runBlocking { service.transfer(FileService.TYPE_ANDROID_MSG_JSON_NOTIFICATION, FileService.PATH_NOTIFY, file) }

    @Test
    fun `a transfer sends START, DATA, the file bytes and RESULT_CHECK in this order`() {
        val glasses = Glasses()
        assertEquals(0, transfer(service(glasses)))
        assertEquals(listOf(0xC4, 0xC4, 0xC5, 0xC4), glasses.sent.map { it.first })
        val start = FileService.sendStart(1, file.size, EvenFileService.crc32(file), FileService.PATH_NOTIFY)
        assertArrayEquals(start, glasses.sent[0].second)
        assertArrayEquals(byteArrayOf(1), glasses.sent[1].second)
        assertArrayEquals(file, glasses.sent[2].second)
        assertArrayEquals(byteArrayOf(2), glasses.sent[3].second)
    }

    @Test
    fun `a phase that answers a status other than 0 ends the transfer with it, nothing more is sent`() {
        val glasses = Glasses(status = mapOf(FileService.CID_SEND_START to 5))
        val service = service(glasses)
        assertEquals(5, transfer(service))
        assertEquals(1, glasses.sent.size)
        assertFalse(service.needsReconnect)
    }

    @Test
    fun `an ack timeout fails the transfer and every later one until a reconnect`() {
        val glasses = Glasses(silent = true)
        val service = service(glasses, timeoutMs = 50)
        assertEquals("ack_timeout", assertThrows(IOException::class.java) { transfer(service) }.message)
        assertTrue(service.needsReconnect)
        assertEquals("needs_reconnect", assertThrows(IllegalStateException::class.java) { transfer(service) }.message)
        assertEquals(1, glasses.sent.size, "nothing is sent while a reconnect is needed")
        service.resetConnection()
        assertFalse(service.needsReconnect)
    }
}
