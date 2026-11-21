// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.fake

import app.hudcompanion.moduleapi.HostRefusedException
import app.hudcompanion.moduleapi.HttpResponse
import app.hudcompanion.moduleapi.VALID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Edges of the refusal rules of the fake HTTP port: hosts outside `networkHosts` and the cut of all egress. */
class FakeHttpPortRefusalEdgeTest {
    private var resolved = 0
    private val host = FakeModuleHost(VALID) { _, _ -> HttpResponse(200, "ok").also { resolved++ } }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "api.example.com\n", "api.example.com ", " api.example.com", "api.example.com\u0000",
            "api.example.com/evil", "api.example.com@evil.example.org", "evil.example.org#api.example.com",
            "xapi.example.com", "api.example.com.evil.example.org", "*.example.com", "api.exаmple.com",
            "api.example.com\r\nHost: evil", "http://api.example.com",
        ],
    )
    fun `a name that only looks like the declared host is refused before the resolver`(name: String) {
        val refused = assertThrows(HostRefusedException::class.java) { host.http.get(name, "/v1") }
        assertEquals(name, refused.host)
        assertEquals(0, resolved)
        assertEquals(1, host.calls.size, "one line per call, whatever the host contains")
    }

    @Test
    fun `refuseAll before any request refuses the declared host too`() {
        host.http.refuseAll()
        assertThrows(HostRefusedException::class.java) { host.http.get("api.example.com", "/v1") }
        assertEquals(0, resolved)
        assertEquals(0, host.http.resolverCalls)
    }

    @Test
    fun `refuseAll twice stays refused and nothing lifts it`() {
        host.http.refuseAll()
        host.http.refuseAll()
        repeat(3) {
            assertThrows(HostRefusedException::class.java) { host.http.get("api.example.com", "/v1") }
        }
        assertEquals(0, resolved)
        assertEquals(3, host.calls.size)
    }

    @Test
    fun `a bad path never hides the refusal, after refuseAll or for an undeclared host`() {
        assertThrows(HostRefusedException::class.java) { host.http.get("other.example.com", "no-slash") }
        host.http.refuseAll()
        assertThrows(HostRefusedException::class.java) { host.http.get("api.example.com", "no-slash") }
        assertEquals(0, resolved)
    }

    @Test
    fun `a cut through the port the module holds is the cut of the port the test holds`() {
        val moduleSide = host.context.http
        assertSame(host.http, moduleSide)
        host.http.refuseAll()
        assertThrows(HostRefusedException::class.java) { moduleSide.get("api.example.com", "/v1") }
        assertEquals(0, resolved)
    }

    @Test
    fun `egress cut by the resolver itself lets that answer through and refuses the next request`() {
        lateinit var cutting: FakeModuleHost
        cutting =
            FakeModuleHost(VALID) { _, _ ->
                cutting.http.refuseAll()
                HttpResponse(200, "last")
            }
        assertEquals("last", cutting.http.get("api.example.com", "/a").body)
        assertThrows(HostRefusedException::class.java) { cutting.http.get("api.example.com", "/b") }
        assertEquals(1, cutting.http.resolverCalls)
    }

    @Test
    fun `a resolver that throws is counted, its error reaches the module and the port stays open`() {
        var fail = true
        val flaky =
            FakeModuleHost(VALID) { _, _ ->
                if (fail) error("network down")
                HttpResponse(200, "back")
            }
        assertThrows(IllegalStateException::class.java) { flaky.http.get("api.example.com", "/a") }
        fail = false
        assertEquals("back", flaky.http.get("api.example.com", "/a").body)
        assertEquals(2, flaky.http.resolverCalls)
    }

    @Test
    fun `two hosts in a manifest are each allowed and a third is refused`() {
        val two = FakeModuleHost(VALID.copy(networkHosts = listOf("a.example.com", "b.example.com")))
        two.http.get("a.example.com", "/x")
        two.http.get("b.example.com", "/x")
        assertThrows(HostRefusedException::class.java) { two.http.get("c.example.com", "/x") }
        assertEquals(2, two.http.resolverCalls)
    }

    @Test
    fun `the cut of one module host does not touch another`() {
        val other = FakeModuleHost(VALID.copy(id = "other"))
        host.http.refuseAll()
        assertEquals(200, other.http.get("api.example.com", "/v1").status)
        assertEquals(emptyList<String>(), other.calls.filter { it.contains("refused") })
    }
}
