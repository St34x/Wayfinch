// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.app.Activity
import android.app.Dialog
import android.os.Handler
import android.os.Looper
import app.hudcompanion.debug.ReEnrolRoute
import app.hudcompanion.debug.proto.ProtoProcess
import app.hudcompanion.debug.proto.ReEnrolDialog
import app.hudcompanion.debug.proto.TryAgain
import app.hudcompanion.service.GlassesFactsReader
import app.hudcompanion.service.LinkBattery
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.LinkWish
import app.hudcompanion.service.glassesCharging
import app.hudcompanion.state.EnrolState
import app.hudcompanion.state.GlassesMirror
import app.hudcompanion.state.GlassesMirrorProcess
import app.hudcompanion.state.batteryPill
import app.hudcompanion.state.deriveGlassesState
import app.hudcompanion.state.linkRowState
import app.hudcompanion.ui.home.redrawOnMirror
import app.hudcompanion.ui.pages.HomeFacts
import app.hudcompanion.ui.pages.isConnecting
import app.hudcompanion.ui.pages.lowMarkAfter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Debug and prototype builds (T1.383a): Home's facts from the process's one Prototype controller (the link status,
 * the revoked flag), the stored wishes, whether the link service runs, the Nearby permission and the adapter, the
 * battery reading (unknown until T1.357) and, since T1.386a, the REAL stored glasses pin and driver state from the
 * glasses controller ([GlassesFactsReader]; the `GlassesWish` proxy for the pin is gone). No stored host is readable
 * outside `:hermeslink` yet, so the host is null. A revoked link opens enrolment ([ReEnrolRoute],
 * as the Prototype screen did) until T1.382c observes it on every shell screen. GS-4: the mirror draws the phone's own
 * copy of the glasses screen from the process's glasses mirror ([mirror]); the battery is the mirror's when it has
 * one, else the link service's reading, and so does the glasses' own charging flag ([glassesCharging]: settings
 * field 13, never a fixed false). The case level (Home's C line, shown only in the case) is the link service's
 * reading's (`LinkBattery.Reading.caseLevel`, from the caseInfo push; 0 % when a docked push leaves soc out).
 * The release twin reads no link.
 */
internal object HomeFeed {
    @Volatile
    private var wasLow = false

    /** The facts now; reads two preference flags (main thread is fine) and no identity store. */
    fun read(screen: Activity): HomeFacts {
        val controller = ProtoProcess.controller(screen)
        val ui = controller.ui.value
        val enrol =
            when {
                ui.revoked -> EnrolState.REVOKED

                !ui.available -> EnrolState.FIRST_RUN

                // the owner has no link: not enrolled, revoked or no identity
                else -> EnrolState.ENROLLED
            }
        val wish = LinkWish(screen).wanted
        val link = linkRowState(enrol, wish, LinkService.linkRunning, ui.link)
        val known = mirror()
        val level = known.battery ?: LinkBattery.reading.g2
        val charging = glassesCharging(known.charging, LinkBattery.reading)
        val battery = batteryPill(level, charging = charging, wasLow = wasLow)
        wasLow = lowMarkAfter(wasLow, battery)
        val facts = GlassesFactsReader.read(screen, controller.glasses, battery)
        val glasses = deriveGlassesState(facts)
        val pairing = isConnecting(glasses, facts)
        val case = LinkBattery.reading.caseLevel
        return HomeFacts(link, host = null, glasses = glasses, battery = battery, caseLevel = case, pairing = pairing)
    }

    /**
     * GS-4 (operator 2026-11-15): what the phone knows of the glasses now, the source of the Home mirror's own copy
     * of the glasses screen (the phone cannot read the firmware's pixels back). Nothing is asked of the glasses.
     */
    fun mirror(): GlassesMirror = GlassesMirrorProcess.holder.mirror.value

    /**
     * T1.383b: Home's banner "Try again" (R3-5): one `retryNow()` through the process's in-flight guard
     * ([TryAgain.home], SEC-SPEC-18), never a wipe, no identity-store read; [done] redraws the slot at once and
     * again when the attempt and its floor ended.
     */
    fun tryAgain(
        screen: Activity,
        done: () -> Unit,
    ) {
        val controller = ProtoProcess.controller(screen)
        val main = Handler(Looper.getMainLooper())
        if (TryAgain.home.tap({ controller.tryAgainNow() }) { main.post(done) }) done()
    }

    /** An attempt or its floor is running (Try again is disabled). */
    fun tryBusy(): Boolean = TryAgain.home.busy()

    /** "Enrol again": PS-52 (T1.376b), the dialog that opens the paste input in re-enrol mode. */
    fun enrolAgain(screen: Activity): Dialog = ReEnrolDialog.show(screen)

    /**
     * Calls [changed] on the main thread on every change of the controller's state, on every page sent to the
     * glasses (T1.263: no polling) and on every change of any glasses mirror field (GS-4: the battery alone too);
     * the answer stops watching.
     */
    fun watch(
        screen: Activity,
        changed: () -> Unit,
    ): () -> Unit {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val reEnrol = ReEnrolRoute(screen)
        scope.launch {
            ProtoProcess.controller(screen).ui.collect {
                reEnrol.check(it.revoked)
                changed()
            }
        }
        scope.launch {
            ProtoProcess
                .controller(screen)
                .glasses.picture
                .drop(1)
                .collect { changed() }
        }
        scope.redrawOnMirror(GlassesMirrorProcess.holder.mirror, changed)
        return {
            scope.cancel()
            reEnrol.close()
        }
    }
}
