// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad

/** What the owner reads before it hands a link out (T1.339): every read is a port, so a test counts and plants. */
internal data class OwnerPorts(
    val offMain: () -> Boolean,
    val debuggable: Boolean,
    val alias: () -> String?,
    val token: () -> TokenLoad,
    val trust: () -> TrustLoad,
    val revoked: () -> Boolean,
    val startupCheck: () -> Unit,
    val log: (String) -> Unit,
    /** SEC-SPEC-02: a swap's commit record is on disk (commit to end of the swap); a throw is unreadable. */
    val swapping: () -> Boolean = { false },
)

/** How the owner builds, stops and watches its one link. [onRevoked] calls its action once, at `REVOKED`. */
internal class OwnerHooks<L : Any>(
    val build: () -> L,
    val stop: (L) -> Unit,
    val isRevoked: (L) -> Boolean,
    val onRevoked: (L, () -> Unit) -> Unit,
)

/**
 * The rules of [LinkEntry], free of Android (T1.339). [link] throws on the main thread before it reads anything. The
 * first call runs the start-up marker check once and waits for it (a check that throws is run again at the next call,
 * and that call hands out nothing). Then a link only when the build is not debuggable (SEC R4), an alias is active, a
 * token is `Present`, the trust is `Trusted` and the revoked flag is not set; a null is never cached. At most one live
 * link: built under [lock] on the first such call, then the same object; at `REVOKED` it is stopped once and dropped,
 * and the next call after a new enrolment builds a new one (SEC R5). Its log lines are fixed tokens only (SEC R6).
 * SEC-SPEC-02 (S3 B1 point 3): while a swap's commit record is on disk no link is handed out or built (the active alias
 * may still be the old key), and [retire] (the swap's stop hook, before `install` retires the old key) stops and drops
 * the live link, so the next call after the swap builds one from the new key.
 */
internal class LinkOwner<L : Any>(
    private val ports: OwnerPorts,
    private val hooks: OwnerHooks<L>,
) {
    private val lock = Any()
    private var live: L? = null
    private var checked = false

    fun link(): L? {
        check(ports.offMain()) { "the link owner runs off the main thread" }
        return synchronized(lock) { linkLocked() }
    }

    /**
     * The swap's stop hook (SEC-SPEC-02): the live link, built from the old key, is stopped by [stop] (the swap's own
     * stop, T1.376a QA I-1: it makes the link's later revocation signals stale; [OwnerHooks.stop] by default) and
     * dropped.
     */
    fun retire(stop: (L) -> Unit = hooks.stop) {
        val old = synchronized(lock) { live.also { live = null } } ?: return
        stop(old)
        ports.log("link owner: dropped reason=swap")
    }

    private fun linkLocked(): L? {
        live?.let { if (hooks.isRevoked(it)) drop(it) }
        val why = if (startupChecked()) runCatching { refusal() }.getOrElse { UNREADABLE } else UNREADABLE
        return if (why != null) none(why) else live ?: built()
    }

    private fun startupChecked(): Boolean {
        if (!checked) checked = runCatching { ports.startupCheck() }.isSuccess
        return checked
    }

    private fun built(): L =
        hooks.build().also { link ->
            live = link
            ports.log("link owner: built")
            hooks.onRevoked(link) { drop(link) }
        }

    private fun refusal(): String? {
        val token by lazy { ports.token() }
        val trust by lazy { ports.trust() }
        return when {
            ports.debuggable -> DEBUGGABLE
            ports.alias() == null -> NOT_ENROLLED
            token is TokenLoad.Missing || trust is TrustLoad.Missing -> NOT_ENROLLED
            token !is TokenLoad.Present || trust !is TrustLoad.Trusted -> UNREADABLE
            ports.revoked() -> REVOKED
            ports.swapping() -> SWAPPING
            else -> null
        }
    }

    private fun drop(link: L) {
        val mine =
            synchronized(lock) {
                (live === link).also { if (it) live = null }
            }
        if (mine) {
            hooks.stop(link)
            ports.log("link owner: dropped reason=revoked")
        }
    }

    private fun none(reason: String): L? {
        ports.log("link owner: none reason=$reason")
        return null
    }

    private companion object {
        const val NOT_ENROLLED = "not_enrolled"
        const val REVOKED = "revoked"
        const val UNREADABLE = "unreadable"
        const val DEBUGGABLE = "debuggable"
        const val SWAPPING = "swapping"
    }
}
