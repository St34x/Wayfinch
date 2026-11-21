// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import java.net.InetAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Sets the endpoint identification algorithm `HTTPS` on every socket of [delegate], so the TLS stack checks the server
 * certificate against the host inside the handshake, before the device certificate is sent (T1.24a security F-1).
 * OkHttp's own hostname verifier and pinner run only after the handshake. Not a trust manager: the trust decision stays
 * with the platform (SAT-PL-10).
 */
internal class HostCheckingSocketFactory(
    private val delegate: SSLSocketFactory,
) : SSLSocketFactory() {
    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(
        s: Socket?,
        host: String?,
        port: Int,
        autoClose: Boolean,
    ): Socket = checked(delegate.createSocket(s, host, port, autoClose))

    override fun createSocket(
        host: String?,
        port: Int,
    ): Socket = checked(delegate.createSocket(host, port))

    override fun createSocket(
        host: String?,
        port: Int,
        localHost: InetAddress?,
        localPort: Int,
    ): Socket = checked(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(
        host: InetAddress?,
        port: Int,
    ): Socket = checked(delegate.createSocket(host, port))

    override fun createSocket(
        address: InetAddress?,
        port: Int,
        localAddress: InetAddress?,
        localPort: Int,
    ): Socket = checked(delegate.createSocket(address, port, localAddress, localPort))

    private fun checked(socket: Socket): Socket {
        val ssl = socket as SSLSocket
        val parameters = ssl.sslParameters
        parameters.endpointIdentificationAlgorithm = ENDPOINT_HTTPS
        ssl.sslParameters = parameters
        return ssl
    }

    private companion object {
        const val ENDPOINT_HTTPS = "HTTPS"
    }
}
