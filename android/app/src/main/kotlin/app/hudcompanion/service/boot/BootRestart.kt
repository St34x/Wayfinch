// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service.boot

import android.content.Context
import android.content.Intent
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.LinkWish
import app.hudcompanion.service.LinkWishStore

/** What one boot or update broadcast did to the link (T1.346): one value per rule of [BootRestart]. */
internal enum class BootStart { FOREIGN, OPTED_OUT, WISH_OFF, NOT_USABLE, STARTED, REFUSED }

/** The stored "Start after restart" opt-in as the boot rules see it: read only (the real one: [BootOptIn]). */
internal interface BootOptInStore {
    val enabled: Boolean
}

/**
 * T1.346 (decision D3, SAT-PL-80, -83; SEC-SPEC-17): the rules of one boot or update broadcast. Only the two system
 * actions in [ACTIONS] count; any other action reads no store and starts nothing. Then the opt-in (OFF by default), the
 * link wish the `Link` switch clears, and an enrolled, not revoked identity (an identity read that throws counts as
 * not usable) must all hold before the service is started once. No store is ever written here: the opt-in is read
 * through a read-only view and the wish only read. The broadcast's extras and data are never read (the receiver hands
 * over the action only).
 */
internal class BootRestart(
    private val optIn: BootOptInStore,
    private val wish: LinkWishStore,
    private val identity: () -> EnrolStarter,
    private val start: () -> Boolean,
) {
    /** Blocks (reads the identity stores): call it off the main thread. */
    fun run(action: String?): BootStart =
        when {
            action !in ACTIONS -> BootStart.FOREIGN
            !optIn.enabled -> BootStart.OPTED_OUT
            !wish.wanted -> BootStart.WISH_OFF
            !usable() -> BootStart.NOT_USABLE
            start() -> BootStart.STARTED
            else -> BootStart.REFUSED
        }

    private fun usable(): Boolean = runCatching { identity().run { enrolled() && !revoked() } }.getOrDefault(false)

    companion object {
        /**
         * The only actions the receiver acts on: both are protected broadcasts only the system can send, and both are
         * exemptions from the background start rule for a foreground service (F3); a `connectedDevice` start from
         * `BOOT_COMPLETED` is not restricted on Android 15 (F4).
         */
        val ACTIONS: Set<String> = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)

        /** The rules over the real stores; the start is [LinkService.startIfWished] (it re-reads the wish). */
        fun of(context: Context): BootRestart {
            val app = context.applicationContext
            return BootRestart(BootOptIn(app), LinkWish(app), { EnrolStarter.of(app) }) {
                LinkService.startIfWished(app)
            }
        }
    }
}

/**
 * The "Start after restart" opt-in (T1.346, decision D3): a per-device local flag, OFF on a fresh install of every
 * build ([DEFAULT]); the operator turns it on on the pilot phone with the switch on the Link page. Never compiled ON.
 */
internal class BootOptIn(
    context: Context,
) : BootOptInStore {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override var enabled: Boolean
        get() = prefs.getBoolean(KEY, DEFAULT)
        set(value) {
            // off is written synchronously: a switch-off must survive a reboot right after it
            prefs.edit().putBoolean(KEY, value).also { if (value) it.apply() else it.commit() }
        }

    companion object {
        /** The value before the user ever touched the switch, in the public build and every other one. */
        const val DEFAULT = false
        private const val FILE = "link_boot"
        private const val KEY = "restart_after_boot"
    }
}
