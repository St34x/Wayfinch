// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.WidgetHooks
import app.hudcompanion.glasses.text.link.LinkTimer
import app.hudcompanion.glasses.text.log.GlassesLog
import java.util.Locale

/**
 * The read-only dashboard-layout probe on service `0x1F` (`DashboardExtPackage`, row WIDGET-LAYOUT-PROBE): the info
 * request (cmd 0) and the reading of its answer (cmd 1).
 * No write frame of this service is built here. Layout `{1 cmd, 2 magic, <cmd + 3>: sub}` (even-g2-protocol
 * `widgets/watchface.py:9-11, 97-106`, open-g2-hub `lib/protocol/watchface.dart:37-40`).
 */
@Suppress("MagicNumber") // reason: the field numbers and values of the reference layout above
internal object LayoutFrames {
    const val SERVICE = WidgetHooks.LAYOUT

    /** APP_REQUEST_PB_FILE_INFO, phone -> glasses. */
    const val INFO = 0

    /** OS_RESPONSE_PB_FILE_INFO, glasses -> phone (firmware `dashboard_ext_pb_file.c:294-314`). */
    const val INFO_REPLY = 1

    /** The largest inbound frame read; a legal info answer is about 60 bytes (SEC-WL-7). */
    private const val MAX_BYTES = 96

    /** The firmware's copy limits of the two strings, in bytes (SEC-WL-7, `dashboard_ext_pb_file.c:51-52`). */
    private const val MAX_VERSION = 15
    private const val MAX_HASH = 31

    /** `{1:0, 2:m, 3:{1:1}}` = `08 00 10 m 1A 02 08 01` (`watchface.py:104-106`, golden `test_g2_widgets.py:117`). */
    fun info(magic: Long): ByteArray =
        ProtoWriter()
            .always(1, INFO.toLong())
            .always(2, magic)
            .message(INFO + 3, ProtoWriter().always(1, 1).bytes())
            .bytes()

    /**
     * The answer `{1:1, 2:m, 4:{1 exists, 2 version, 3 hash}}` (`watchface.py:228-230`, golden
     * `test_g2_widgets.py:147-148`) as exists and the byte lengths of the two strings, or null when [payload] is not
     * one (another command, no field 4, an unreadable message) or is [refused].
     */
    fun reply(payload: ByteArray): LayoutInfo? {
        val fields = payload.takeUnless { refused(it) }?.let(ProtoFields::read)
        val command = fields?.firstOrNull { it.isVarint(1) }?.value
        val sub = fields?.firstOrNull { it.number == INFO_REPLY + 3 }?.bytes
        val info = sub?.let(ProtoFields::read)
        if (command != INFO_REPLY.toLong() || info == null) return null
        return LayoutInfo(
            exists = info.firstOrNull { it.isVarint(1) }?.value ?: 0,
            version = info.firstOrNull { it.number == 2 }?.bytes?.size ?: 0,
            hash = info.firstOrNull { it.number == 3 }?.bytes?.size ?: 0,
        )
    }

    /**
     * True when an inbound `0x1F` [payload] is refused, log only (security review of the 0x1F rows, SEC-WL-7): over
     * [MAX_BYTES] bytes, unreadable by [ProtoFields] (a wire type other than 0 / 2 included), a field number twice, or
     * an info answer whose field 4 is unreadable, holds a field number twice, a version over [MAX_VERSION] or a hash
     * over [MAX_HASH] bytes.
     */
    fun refused(payload: ByteArray): Boolean {
        val fields = payload.takeIf { it.size <= MAX_BYTES }?.let(ProtoFields::read)
        return fields == null || repeats(fields) || badInfo(fields)
    }

    private fun badInfo(fields: List<ProtoField>): Boolean {
        val sub = fields.firstOrNull { it.number == INFO_REPLY + 3 }?.bytes
        if (fields.none { it.isVarint(1) && it.value == INFO_REPLY.toLong() } || sub == null) return false
        val info = ProtoFields.read(sub)
        return info == null || repeats(info) || size(info, 2) > MAX_VERSION || size(info, 3) > MAX_HASH
    }

    private fun repeats(fields: List<ProtoField>): Boolean = fields.distinctBy { it.number }.size != fields.size

    private fun size(
        fields: List<ProtoField>,
        number: Int,
    ): Int = fields.firstOrNull { it.number == number }?.bytes?.size ?: 0
}

/** What the glasses report about their layout file: [exists] as sent, [version] and [hash] as byte lengths only. */
internal data class LayoutInfo(
    val exists: Long,
    val version: Int,
    val hash: Int,
) {
    /** The device-log line: lengths only, never the strings. */
    fun line(): String = String.format(Locale.ROOT, "layout: exists=%d version=%d hash=%d", exists, version, hash)
}

/**
 * The gate row of service `0x1F`: only the info request passes, byte for byte as [LayoutFrames.info] builds it for
 * a magic 0..255 (the magic is read as in [WidgetRow]); every other `0x1F` frame is denied (cmd 2 and cmd 5 write,
 * cmd 1, 3, 4, 6, 7 are the glasses' own); no other service is touched.
 */
internal object LayoutRow {
    private const val MAX_MAGIC = 255L

    /** The commands of `0x1F` the phone may send: the info request only. */
    val COMMANDS: Set<Int> = setOf(LayoutFrames.INFO)

    /** True unless [serviceId] is `0x1F` and [payload] is not exactly the info request. */
    fun admits(
        serviceId: Int,
        command: Int,
        payload: ByteArray,
    ): Boolean {
        if (serviceId != LayoutFrames.SERVICE) return true
        val magic =
            ProtoFields
                .read(payload)
                ?.getOrNull(1)
                ?.takeIf { it.isVarint(2) && it.value in 0L..MAX_MAGIC }
                ?.value
        return command == LayoutFrames.INFO && magic != null && payload.contentEquals(LayoutFrames.info(magic))
    }
}

/**
 * The log-only sink of inbound `0x1F` ([WidgetHooks.layout]) and the sender of the info request (the app asks for the
 * layout itself, it does not wait for the glasses to send it): [connected] asks each arm once per connect, each with
 * its own magic; an arm with no
 * answer after [RETRY_MS] is asked once more with a new magic, then gets one `layout: no answer arm=<L|R>` line; [down]
 * ends the connect and drops what was outstanding. Only the answer with the outstanding magic from the asked arm
 * becomes one [LayoutInfo.line]; any other info answer one `layout: rx unexpected cmd=1 bytes=<n>` line; any other
 * `0x1F` frame one `layout: rx cmd=<n> bytes=<n>` line, a frame [LayoutFrames.refused] one `layout: rx bad bytes=<n>`
 * line; never payload bytes. No inbound frame sends anything.
 * Every send goes to [port] (null: nothing is sent) and the retry waits on [timer].
 */
internal class LayoutProbe(
    private val log: GlassesLog,
    private val timer: LinkTimer = LinkTimer { _, _ -> {} },
    private val port: () -> WidgetPort? = { null },
) : WidgetHooks.Sink {
    private class Ask(
        val magic: Long,
        val retried: Boolean,
        val cancel: () -> Unit,
    )

    private val lock = Any()
    private var asked = false
    private val waiting = HashMap<Boolean, Ask>()

    /** The connect is authenticated: the first call of a connect asks both arms; later calls of it do nothing. */
    fun connected() {
        val first =
            synchronized(lock) {
                val was = asked
                asked = true
                !was
            }
        if (first) {
            ask(left = true, retried = false)
            ask(left = false, retried = false)
        }
    }

    /** The link went down: the next [connected] is a new connect; outstanding requests and their retries end. */
    fun down() {
        val ended =
            synchronized(lock) {
                asked = false
                waiting.values.toList().also { waiting.clear() }
            }
        ended.forEach { it.cancel() }
    }

    override fun frame(
        serviceId: Int,
        payload: ByteArray,
        left: Boolean,
    ) {
        val info = LayoutFrames.reply(payload)
        val rx = String.format(Locale.ROOT, "layout: rx cmd=%d bytes=%d", FieldOne.command(payload), payload.size)
        val text =
            when {
                LayoutFrames.refused(payload) -> String.format(Locale.ROOT, "layout: rx bad bytes=%d", payload.size)
                info == null -> rx
                answered(payload, left) -> info.line()
                else -> String.format(Locale.ROOT, "layout: rx unexpected cmd=1 bytes=%d", payload.size)
            }
        log.line(text)
    }

    /** True when [payload] carries the outstanding magic of arm [left]; that arm is then done (its retry ends). */
    private fun answered(
        payload: ByteArray,
        left: Boolean,
    ): Boolean {
        val magic = ProtoFields.read(payload)?.firstOrNull { it.isVarint(2) }?.value
        val done =
            synchronized(lock) {
                waiting[left]?.takeIf { it.magic == magic }?.also { waiting.remove(left) }
            }
        done?.cancel?.invoke()
        return done != null
    }

    private fun ask(
        left: Boolean,
        retried: Boolean,
    ) {
        val target = port() ?: return
        val magic = target.nextMagic().toLong()
        synchronized(lock) {
            if (!asked) return
            val cancel = timer.after(RETRY_MS) { timedOut(left, magic) }
            waiting[left] = Ask(magic, retried, cancel)
        }
        target.write(LayoutFrames.SERVICE, LayoutFrames.info(magic), left)
    }

    private fun timedOut(
        left: Boolean,
        magic: Long,
    ) {
        val late =
            synchronized(lock) {
                waiting[left]?.takeIf { it.magic == magic }?.also { waiting.remove(left) }
            } ?: return
        if (late.retried) {
            log.line(if (left) "layout: no answer arm=L" else "layout: no answer arm=R")
        } else {
            ask(left, retried = true)
        }
    }

    private companion object {
        /** The wait before the one retry (the security review of the 0x1F rows: one retry after 3 s, no loop). */
        const val RETRY_MS = 3_000L
    }
}
