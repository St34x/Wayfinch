// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.app.Activity
import android.app.Dialog
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.LinkWish
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.EnrolState
import app.hudcompanion.state.GlassesMirror
import app.hudcompanion.state.GlassesMirrorProcess
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.linkRowState
import app.hudcompanion.ui.pages.HomeFacts

/**
 * Release (T1.383a): no link session and no glasses yet (`LinkSessions` has none), so Home shows the stored link wish
 * against a service that runs no link ("Off" or "Stopped") and no paired glasses. Nothing to watch. GS-4: the mirror
 * reads the process's glasses mirror as the debug twin does ([mirror]); with no paired glasses the mirror card is
 * hidden (G0) in any case, so the release Home draws no copy of the glasses screen until a release glasses source
 * exists (T1.386b).
 */
internal object HomeFeed {
    fun read(screen: Activity): HomeFacts =
        HomeFacts(
            linkRowState(EnrolState.ENROLLED, LinkWish(screen).wanted, LinkService.linkRunning, LinkStatus()),
            host = null,
            glasses = GlassesState.G0_NOT_PAIRED,
            battery = BatteryPill.None,
        )

    fun mirror(): GlassesMirror = GlassesMirrorProcess.holder.mirror.value

    @Suppress("UnusedParameter") // reason: the debug twin's signature; release runs no link, so nothing to retry
    fun tryAgain(
        screen: Activity,
        done: () -> Unit,
    ) = Unit

    @Suppress("FunctionOnlyReturningConstant") // reason: the debug twin's signature; release runs no link to retry
    fun tryBusy(): Boolean = false

    @Suppress("UnusedParameter", "FunctionOnlyReturningConstant") // reason: the debug twin's signature; no PS-52 here
    fun enrolAgain(screen: Activity): Dialog? = null

    @Suppress("UnusedParameter") // reason: the debug twin's signature; release has nothing that changes
    fun watch(
        screen: Activity,
        changed: () -> Unit,
    ): () -> Unit = {}
}
