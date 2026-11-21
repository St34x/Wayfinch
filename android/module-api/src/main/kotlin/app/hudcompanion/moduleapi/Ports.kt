// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

/** A drawing surface clipped to the bounds of one region. */
public interface RegionCanvas {
    public val region: Region

    public fun show(text: String)

    public fun clear()
}

/** The glasses regions a module declared. [canvas] refuses a region the manifest lacks, and [Region.SYSTEM] always. */
public interface RegionsPort {
    public fun canvas(region: Region): RegionCanvas
}

/** Receives one input (a gesture name from the manifest `input`) while the module owns the focused region. */
public fun interface InputListener {
    public fun onInput(input: String)
}

/** Input events routed to the module. */
public interface InputPort {
    public fun listen(listener: InputListener)
}

/** Reads of the core broker, limited to the manifest `reads`. The value is text; null means not available now. */
public interface DataPort {
    public fun read(id: String): String?
}

/** What a request to a host that the module may not call raises, before any name lookup. */
public class HostRefusedException(
    public val host: String,
) : RuntimeException("host refused: $host")

/** The answer of a request that was sent. */
public data class HttpResponse(
    public val status: Int,
    public val body: String,
)

/**
 * The HTTP port a module gets: our server plus the manifest `networkHosts` of the enabled modules, nothing else. A
 * module cannot cut egress: that is [RevocableHttpPort], held by the core. The implementation sends https to port 443
 * only, compares the host exactly (lower case), follows no redirect or re-checks every hop against the allowlist,
 * checks the address the name resolved to (a public name may point at a private one) and caps the response body.
 */
public interface HttpPort {
    /**
     * [path] starts with `/`. Throws [HostRefusedException] for a host outside the allowlist, and for every host once
     * egress was cut.
     */
    public fun get(
        host: String,
        path: String,
    ): HttpResponse
}

/** The core's side of [HttpPort]: it can cut all egress. Held by the registry, never handed to a module. */
public interface RevocableHttpPort : HttpPort {
    /** Refuses every host from now on and closes the open connections, WebSockets included. One-way. */
    public fun refuseAll()
}

/** Messages to and from the module's server counterpart (same module id), while the server link is up. */
public interface ServerPort {
    public fun send(message: String)

    public fun onMessage(handler: (String) -> Unit)
}

/** The module's own settings namespace; keys are relative to it. */
public interface SettingsPort {
    public fun get(key: String): String?

    public fun set(
        key: String,
        value: String,
    )
}

/** Runs [tick] on a timer no faster than the manifest `refreshS`. */
public interface SchedulerPort {
    public fun schedule(tick: () -> Unit)
}

/** The module's string catalog: the text for a resource key in the UI language. */
public interface StringsPort {
    public fun get(key: String): String
}
