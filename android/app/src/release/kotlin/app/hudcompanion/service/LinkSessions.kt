// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.content.Context

/**
 * Release: no link screen yet (T1.25 / T1.37a), so no session ([LinkService] only holds an enrolment attempt), no hook.
 */
internal object LinkSessions {
    @Suppress("MayBeConst") // reason: the debug build's twin of this name is a var test hook
    val refuseForeground = false

    val of: (Context) -> LinkSession? = { null }
}
