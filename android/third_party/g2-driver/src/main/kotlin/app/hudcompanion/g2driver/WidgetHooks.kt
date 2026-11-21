// SPDX-License-Identifier: Apache-2.0
// Host shim, not upstream code (see UPSTREAM.md, "Host shims").
package app.hudcompanion.g2driver

import java.util.WeakHashMap

/**
 * The dashboard-widget seam of the vendored driver (T1.457). Hunk W1 (the driver's `init` block) attaches one [Seam]
 * per driver instance: the driver's own `buildPackets` (so [DriverHooks.frameGate] decides again for every frame) and
 * `sendToGlasses` to one arm, its magic counter and its hub heartbeat message. Hunk W2 (`handleNotifyData`) routes
 * every inbound `0x01` (dashboard) and `0x0C` (quick list) payload to [sink] instead of the driver's own dashboard
 * handler, so the driver's both-arm reply to a `0x01` command 3 is no longer built. Null [sink] (default) drops them;
 * a sink that throws loses that frame only (a `VirtualMachineError` goes on).
 */
object WidgetHooks {
    private const val UNSIGNED_BYTE = 0xFF
    private const val LEFT = "L"

    /** One frame to the left ([left]) or the right arm, through the driver's packet builder and its gate. */
    fun interface Send {
        fun frame(
            serviceId: Int,
            payload: ByteArray,
            left: Boolean,
        )
    }

    /** Takes one inbound `0x01` / `0x0C` payload, raw, with the arm it came from. */
    fun interface Sink {
        fun frame(
            serviceId: Int,
            payload: ByteArray,
            left: Boolean,
        )
    }

    /** The send side of one driver instance: [heartbeat] is its hub heartbeat message (`0xE0:12`), unchanged. */
    class Seam internal constructor(
        private val heartbeatBytes: ByteArray,
        private val magic: () -> Int,
        private val send: Send,
    ) {
        val heartbeat: ByteArray get() = heartbeatBytes.copyOf()

        /** The driver's next magic random (0..255). */
        fun nextMagic(): Int = magic()

        fun write(
            serviceId: Int,
            payload: ByteArray,
            left: Boolean,
        ) = send.frame(serviceId, payload, left)
    }

    @Volatile var sink: Sink? = null

    /**
     * The sink of service [LAYOUT] (`0x1F`, the dashboard layout file, row WIDGET-LAYOUT-PROBE): hunk W2 routes inbound
     * `0x1F` here and never to [sink]; null (default) drops them.
     */
    @Volatile var layout: Sink? = null

    /** The dashboard layout service (`DashboardExtPackage`, even-g2-protocol `widgets/watchface.py:52`). */
    const val LAYOUT = 0x1F

    private val seams = WeakHashMap<Any, Seam>()

    /** Called by hunk W1 once per driver instance ([owner]); a later call for the same owner replaces the seam. */
    fun attach(
        owner: Any,
        heartbeat: ByteArray,
        magic: () -> Int,
        send: Send,
    ) {
        synchronized(seams) { seams[owner] = Seam(heartbeat.copyOf(), magic, send) }
    }

    /** The seam of the driver instance [owner], or null when none was attached. */
    fun seam(owner: Any): Seam? = synchronized(seams) { seams[owner] }

    /**
     * Called by hunk W2 for every inbound `0x01` / `0x0C` / `0x1F` frame; [sourceKey] is the driver's arm key "L" or
     * "R". `0x1F` goes to [layout] only, the others to [sink] only.
     */
    @Suppress("TooGenericExceptionCaught") // a sink problem is never worth a crashed notify handler; VM errors go on
    fun inbound(
        serviceId: Byte,
        payload: ByteArray,
        sourceKey: String,
    ) {
        val service = serviceId.toInt() and UNSIGNED_BYTE
        val target = if (service == LAYOUT) layout else sink
        try {
            target?.frame(service, payload, sourceKey == LEFT)
        } catch (e: VirtualMachineError) {
            throw e
        } catch (_: Throwable) {
            // the frame is lost, the driver goes on
        }
    }
}
