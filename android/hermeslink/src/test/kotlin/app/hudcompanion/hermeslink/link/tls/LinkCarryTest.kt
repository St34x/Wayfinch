// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Carried into T1.24b from the T1.24a gates and its fix round: the factory takes a `Dns` and a `SocketFactory`, never
 * a whole client (row O04, security F6 a/b), the ping interval (security F3), one client builder (F6 c). The URL step
 * moved to `LinkHardeningTest` with `connectTo` made private (T1.24i).
 */
class LinkCarryTest {
    private val fx = TlsFixture()

    @Test
    fun `O04 no public constructor of LinkClientFactory takes an OkHttpClient`() {
        val constructors = LinkClientFactory::class.java.constructors.toList()
        assertTrue(constructors.any { Dns::class.java in it.parameterTypes }, "positive control: $constructors")
        val takingClient = constructors.filter { OkHttpClient::class.java in it.parameterTypes }
        assertEquals(emptyList<Any>(), takingClient.map { it.toString() })
    }

    @Test
    fun `O04 control - the link client has the fixture's Dns and SocketFactory and OkHttp's defaults otherwise`() {
        val client = (fx.planner().plan(fx.inputs(fx.server)) as LinkPlan.Connect).client
        assertSame(fx.countingDns, client.dns)
        assertSame(fx.countingSockets, client.socketFactory)
        assertEquals(emptyList<Interceptor>(), client.interceptors + client.networkInterceptors)
        assertNull(client.cache)
        assertSame(OkHttpClient().hostnameVerifier, client.hostnameVerifier)
        fx.server.shutdown()
    }

    @Test
    fun `F3 the link client pings every 25 seconds`() {
        val client = (fx.planner().plan(fx.inputs(fx.server)) as LinkPlan.Connect).client
        assertEquals(PING_MILLIS, client.pingIntervalMillis)
        fx.server.shutdown()
    }

    @Test
    fun `one client builder - no link source outside LinkClientFactory builds or extends an OkHttp client`() {
        val root = File("src/main/kotlin/app/hudcompanion/hermeslink/link")
        val sources = root.walk().filter { it.extension == "kt" }.toList()
        assertTrue(sources.size >= MIN_SOURCES, "scan found ${sources.size} files under ${root.absolutePath}")
        val (factory, others) = sources.partition { it.invariantSeparatorsPath.endsWith("tls/LinkClientFactory.kt") }
        assertEquals(1, factory.size)
        assertTrue(chained(factory.single()).any { line -> BUILDERS.any { it in line } }, "positive control")
        val found =
            others.flatMap { f ->
                chained(f).filter { line -> BUILDERS.any { it in line } }.map { "${f.name}: ${it.trim()}" }
            }
        assertEquals(emptyList<String>(), found - NOT_CLIENTS)
    }

    /** [file]'s lines with call chains joined, so `OkHttpClient` and `.Builder()` on two lines read as one. */
    private fun chained(file: File): List<String> = file.readText().replace(CHAIN, ".").lines()

    private companion object {
        const val MIN_SOURCES = 10
        const val PING_MILLIS = 25_000
        val BUILDERS =
            listOf(
                "OkHttpClient(",
                "OkHttpClient.Builder(",
                ".sslSocketFactory(",
                ".newBuilder()",
                ".addInterceptor(",
                ".addNetworkInterceptor(",
                ".eventListener(",
                ".eventListenerFactory(",
                ".hostnameVerifier(",
            )

        /** Hits that build no client ("File.kt: line", e.g. an `HttpUrl` or `Request` `.newBuilder()`); none today. */
        val NOT_CLIENTS = emptySet<String>()
        val CHAIN = Regex("""\s*\n\s*\.""")
    }
}
