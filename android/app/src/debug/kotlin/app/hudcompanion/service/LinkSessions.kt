// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.content.Context
import app.hudcompanion.debug.proto.ProtoProcess

/**
 * The session of [LinkService] in the debug and prototype builds (T1.343): the process's one Prototype controller (the
 * server link from the link owner, T1.339, and the glasses adapter). The test hooks live here, never in release.
 */
internal object LinkSessions {
    /** Test hook: set before a test starts the service and reset after. */
    @Volatile
    var testSession: LinkSession? = null

    /** Test hook: every `startForeground` acts as refused by the platform (the background-restart refusal). */
    @Volatile
    var refuseForeground = false

    fun of(app: Context): LinkSession? = testSession ?: ProtoProcess.controller(app)
}
