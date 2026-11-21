// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.revoke

import android.content.SharedPreferences
import app.hudcompanion.core.revoke.RevokedFlagStorage

/**
 * One preference string. Every change is `commit()`ed, never `apply()`ed, and a `false` from `commit()` throws: a
 * flag that is not on disk must not look stored (2026-10-23 note under T1.24). Android's `commit()` changes the
 * in-memory map before the disk write it reports, so after a `false` every [read] commits the value again and throws
 * while that still fails: a value only in memory never reads as stored (SEC SF-2).
 */
internal class CommittedPref(
    private val prefs: SharedPreferences,
    private val key: String,
) {
    private var unsynced = false

    /** Serialised with [write] (R2-N5): a re-commit on read never lands after another thread's write. */
    @Synchronized
    fun read(): String? = prefs.getString(key, null).also { if (unsynced) write(it) }

    @Synchronized
    fun write(value: String?) {
        val editor = prefs.edit()
        if (value == null) editor.remove(key) else editor.putString(key, value)
        unsynced = !editor.commit()
        check(!unsynced) { "preference not committed" }
    }
}

/**
 * The revoked flag's [RevokedFlagStorage] over a preference. The app holds one `PersistedRevokedFlag` per storage.
 * Internal (SEC SF-12): `save(null)` clears the flag, so the only clear path outside this module is
 * `RevokeWiring.clearAfterNewEnrolment` (SAT-PL-74).
 */
internal class PrefsRevokedFlagStorage(
    prefs: SharedPreferences,
) : RevokedFlagStorage {
    private val pref = CommittedPref(prefs, "revoked_identity")

    override fun load(): String? = pref.read()

    override fun save(revokedIdentity: String?): Unit = pref.write(revokedIdentity)
}

/**
 * The wipe-pending flag (Security N-14): set before `TokenStore.wipe()`, cleared only once it returned true.
 * Internal (SEC SF-12): its [clear] is reached from outside only through `RevokeWiring.clearAfterNewEnrolment`.
 */
internal class WipePending(
    prefs: SharedPreferences,
) {
    private val pref = CommittedPref(prefs, "wipe_pending")

    fun isSet(): Boolean = pref.read() != null

    fun mark(): Unit = pref.write("1")

    fun clear() {
        if (isSet()) pref.write(null)
    }
}
