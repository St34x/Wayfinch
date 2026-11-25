// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.content.Context
import app.hudcompanion.conversation.DictationWiring
import app.hudcompanion.conversation.PhoneDictation
import app.hudcompanion.core.settings.SettingsStore

/**
 * What [LinkService] owns while the link is wanted (T1.343): the server link and the glasses link of the build (the
 * variant's `LinkSessions`; the release build has none yet). The service opens it on its worker (it may read the
 * stores) and closes it on `Stop` and when the service ends. [open] calls `ended` when the session cannot run (no
 * enrolled link, the revoked flag, the start-up marker: the owner's rules) or the server revoked this device; the
 * service then stops and its notification goes.
 */
internal interface LinkSession {
    fun open(ended: () -> Unit = {})

    fun close()

    /**
     * T1.374 R1-4: the network returned; one attempt now instead of the rest of the backoff wait, never while a
     * connection is live. Called on the service's worker (it may read the stores). The default does nothing.
     */
    fun retryNow() = Unit

    /**
     * T1.377b R4-5: [changed] is called when the server link comes up (`welcome`) or drops, once per change, on any
     * thread; set before [open], the newest callback replaces the older one. The default never calls it.
     */
    fun watchLink(changed: (LinkChange) -> Unit) = Unit

    /**
     * T1.371: true once the server revoked this device (close 4403 or a marked 403; the identity is already wiped);
     * the service then clears the link wish when the session ends, so nothing restarts the dead identity.
     */
    val revoked: Boolean get() = false

    /**
     * The phone dictation of the composer mic over this session's own server link and its one voice lease, so a
     * glasses turn and a dictation never hold the voice together; null = none (no running link now, or a build without
     * a link session). Main thread.
     */
    fun dictation(store: SettingsStore): DictationWiring? = null

    /** The dictation the shell bound from [dictation]: the session stops it on a link drop and on revocation. */
    fun follow(phone: PhoneDictation): PhoneDictation = phone

    /**
     * The activity that bound [phone] is destroyed: the session forgets it if it still follows it (a newer activity's
     * dictation stays followed), so no link drop or revocation reaches it and no reference to that activity is kept.
     */
    fun unfollow(phone: PhoneDictation) = Unit
}

/** The stored "the user wants the link" flag as the enrolment path and the tests see it (the real one: [LinkWish]). */
internal interface LinkWishStore {
    var wanted: Boolean
}

/**
 * Whether the user wants the link (T1.343): set by a start from a visible screen, cleared by `Stop`. Every restart
 * trigger reads it: the sticky restart after a kill here, boot (T1.346) and presence (T1.268) later. A flag only.
 */
internal class LinkWish(
    context: Context,
) : LinkWishStore,
    NotificationAskStore {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override var wanted: Boolean
        get() = prefs.getBoolean(KEY, false)
        set(value) {
            // T1.371: false is written synchronously: a revocation's clear must survive a process death right after
            prefs.edit().putBoolean(KEY, value).also { if (value) it.apply() else it.commit() }
        }

    /** T1.345: the Settings fallback ask of the notification permission was made (once; not the enrolment ask). */
    override var notificationAsked: Boolean
        get() = prefs.getBoolean(ASKED_KEY, false)
        set(value) = prefs.edit().putBoolean(ASKED_KEY, value).apply()

    private companion object {
        const val FILE = "link_service"
        const val KEY = "wanted"
        const val ASKED_KEY = "notification_asked"
    }
}

/** Whether the user wants the glasses connected (T1.344): set by Connect, cleared by Cancel and Forget; a flag only. */
internal class GlassesWish(
    context: Context,
) : GlassesWishStore {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override var wanted: Boolean
        get() = prefs.getBoolean(KEY, false)
        set(value) {
            // false is written synchronously: Forget and Cancel must survive a process death right after them
            prefs.edit().putBoolean(KEY, value).also { if (value) it.apply() else it.commit() }
        }

    private companion object {
        const val FILE = "link_service"
        const val KEY = "glasses_wanted"
    }
}
