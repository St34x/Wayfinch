// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.fake

import app.hudcompanion.moduleapi.HostRefusedException
import app.hudcompanion.moduleapi.HttpResponse
import app.hudcompanion.moduleapi.ModuleManifest
import app.hudcompanion.moduleapi.VALID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** The HTTP fake refuses before its resolver runs; the resolver here counts on its own, apart from the fake. */
class FakeHttpPortTest {
    private var resolved = 0

    private fun host(manifest: ModuleManifest = VALID): FakeModuleHost =
        FakeModuleHost(manifest) { _, path ->
            resolved++
            HttpResponse(200, "body of $path")
        }

    @Test
    fun `a declared host reaches the resolver once and its answer comes back`() {
        val host = host()
        assertEquals(HttpResponse(200, "body of /v1"), host.http.get("api.example.com", "/v1"))
        assertEquals(1, resolved)
        assertEquals(1, host.http.resolverCalls)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "other.example.com", "example.com", "API.EXAMPLE.COM", "api.example.com.", "api.example.com:443", "",
        ],
    )
    fun `a host outside the allowlist is refused with zero resolver calls`(name: String) {
        val host = host()
        val refused = assertThrows(HostRefusedException::class.java) { host.http.get(name, "/v1") }
        assertEquals(name, refused.host)
        assertEquals(0, resolved)
        assertEquals(0, host.http.resolverCalls)
    }

    @Test
    fun `after refuseAll even the declared host is refused and the resolver is not called again`() {
        val host = host()
        host.http.get("api.example.com", "/v1")
        host.http.refuseAll()
        assertThrows(HostRefusedException::class.java) { host.http.get("api.example.com", "/v1") }
        assertThrows(HostRefusedException::class.java) { host.http.get("other.example.com", "/v1") }
        assertEquals(1, resolved)
        assertEquals(1, host.http.resolverCalls)
    }

    @ParameterizedTest
    @ValueSource(strings = ["api.example.com", "localhost", "todo.example.org"])
    fun `a manifest with no hosts refuses every host with zero resolver calls`(name: String) {
        val host = host(VALID.copy(networkHosts = emptyList(), hostReasonKeys = emptyMap()))
        assertThrows(HostRefusedException::class.java) { host.http.get(name, "/v1") }
        assertEquals(0, resolved)
    }

    @Test
    fun `a path without a leading slash is a bug of the module and never reaches the resolver`() {
        val host = host()
        assertThrows(IllegalArgumentException::class.java) { host.http.get("api.example.com", "v1") }
        assertEquals(0, resolved)
    }

    @Test
    fun `refused and sent requests are both recorded`() {
        val host = host()
        runCatching { host.http.get("other.example.com", "/a") }
        host.http.get("api.example.com", "/b")
        assertEquals(listOf("http.get other.example.com/a", "http.get api.example.com/b"), host.calls)
    }
}
