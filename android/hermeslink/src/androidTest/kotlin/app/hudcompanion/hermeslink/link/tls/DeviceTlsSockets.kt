// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import okhttp3.tls.HandshakeCertificates
import java.io.Closeable
import java.net.InetAddress
import java.net.Socket
import java.security.cert.Certificate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

/**
 * The plain socket factory of the test client: counts every socket it makes into [calls] (SAT-PL-26 zero-connect).
 * This file holds the emulator copies of the unit tests' socket helpers (T1.24h item 10).
 */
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

/** A server socket factory that enables only [protocols] (the TLS 1.2-only server of SAT-PL-52). */
class ProtocolsFactory(
    private val delegate: SSLSocketFactory,
    private val protocols: Array<String>,
) : SSLSocketFactory() {
    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(
        s: Socket?,
        host: String?,
        port: Int,
        autoClose: Boolean,
    ): Socket = only(delegate.createSocket(s, host, port, autoClose))

    override fun createSocket(
        host: String?,
        port: Int,
    ): Socket = only(delegate.createSocket(host, port))

    override fun createSocket(
        host: String?,
        port: Int,
        localHost: InetAddress?,
        localPort: Int,
    ): Socket = only(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(
        host: InetAddress?,
        port: Int,
    ): Socket = only(delegate.createSocket(host, port))

    override fun createSocket(
        address: InetAddress?,
        port: Int,
        localAddress: InetAddress?,
        localPort: Int,
    ): Socket = only(delegate.createSocket(address, port, localAddress, localPort))

    private fun only(socket: Socket): Socket {
        (socket as SSLSocket).enabledProtocols = protocols
        return socket
    }
}

/** A bare TLS server on localhost that asks for a client certificate and records the first handshake's one. */
class RawTlsServer(
    certs: HandshakeCertificates,
) : Closeable {
    private val listener =
        certs
            .sslContext()
            .serverSocketFactory
            .createServerSocket(0, BACKLOG, InetAddress.getByName(DeviceTlsFixture.HOST)) as SSLServerSocket
    private val seen = CompletableFuture<List<Certificate>>()

    val port: Int get() = listener.localPort

    init {
        listener.wantClientAuth = true
        thread(isDaemon = true, name = "raw-tls") { acceptAll() }
    }

    /** The client certificates of the first connection; empty when the handshake failed or the client sent none. */
    fun clientCerts(): List<Certificate> = seen.get(WAIT_SECONDS, TimeUnit.SECONDS)

    override fun close() = listener.close()

    private fun acceptAll() {
        while (!listener.isClosed) {
            val socket = runCatching { listener.accept() as SSLSocket }.getOrNull() ?: return
            socket.use { serve(it) }
        }
    }

    private fun serve(socket: SSLSocket) {
        val certs =
            runCatching {
                socket.startHandshake()
                socket.session.peerCertificates.toList()
            }.getOrDefault(emptyList())
        seen.complete(certs)
        runCatching { answer(socket) }
    }

    /** Reads the request head and answers `200` with no body, so a connecting client ends at once. */
    private fun answer(socket: SSLSocket) {
        val reader = socket.inputStream.bufferedReader()
        do {
            val line = reader.readLine()
        } while (!line.isNullOrEmpty())
        socket.outputStream.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        socket.outputStream.flush()
    }

    private companion object {
        const val BACKLOG = 4
        const val WAIT_SECONDS = 5L
    }
}
