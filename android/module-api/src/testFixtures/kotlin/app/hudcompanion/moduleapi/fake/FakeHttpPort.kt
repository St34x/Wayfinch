// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.fake

import app.hudcompanion.moduleapi.HostRefusedException
import app.hudcompanion.moduleapi.HttpResponse
import app.hudcompanion.moduleapi.RevocableHttpPort

/**
 * The HTTP port of a test. A host outside [allowedHosts] (compared exactly, as the real port does) and every host
 * after [refuseAll] raise [HostRefusedException] BEFORE [resolver] is called, so [resolverCalls] counts only requests
 * that would have left the phone. An empty allowlist (a manifest with `networkHosts: []`) refuses everything.
 */
public class FakeHttpPort(
    private val allowedHosts: List<String>,
    private val calls: MutableList<String>,
    private val resolver: (host: String, path: String) -> HttpResponse,
) : RevocableHttpPort {
    private var refusingAll = false

    /** How many requests got past the allowlist to the resolver. */
    public var resolverCalls: Int = 0
        private set

    override fun refuseAll() {
        refusingAll = true
    }

    override fun get(
        host: String,
        path: String,
    ): HttpResponse {
        calls += "http.get $host$path"
        if (refusingAll || host !in allowedHosts) throw HostRefusedException(host)
        require(path.startsWith("/")) { "path starts with /: $path" }
        resolverCalls++
        return resolver(host, path)
    }
}
