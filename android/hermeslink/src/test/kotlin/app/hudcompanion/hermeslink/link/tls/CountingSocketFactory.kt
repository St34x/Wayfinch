// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

/** The plain socket factory of the test client: counts every socket it makes into [calls] (SAT-PL-26 zero-connect). */
class CountingSocketFactory(
    private val calls: AtomicInteger,
) : SocketFactory() {
    private val delegate: SocketFactory = getDefault()

    override fun createSocket(): Socket = counted(delegate.createSocket())

    override fun createSocket(
        host: String?,
        port: Int,
    ): Socket = counted(delegate.createSocket(host, port))

    override fun createSocket(
        host: String?,
        port: Int,
        localHost: InetAddress?,
        localPort: Int,
    ): Socket = counted(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(
        host: InetAddress?,
        port: Int,
    ): Socket = counted(delegate.createSocket(host, port))

    override fun createSocket(
        address: InetAddress?,
        port: Int,
        localAddress: InetAddress?,
        localPort: Int,
    ): Socket = counted(delegate.createSocket(address, port, localAddress, localPort))

    private fun counted(socket: Socket): Socket {
        calls.incrementAndGet()
        return socket
    }
}
