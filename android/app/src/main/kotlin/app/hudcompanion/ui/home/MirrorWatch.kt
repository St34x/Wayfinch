// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.state.GlassesMirror
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * GS-4: calls [changed] once for every new value of [mirror] after the one shown now, so a change of ANY mirror
 * field redraws Home (the battery alone too: before, Home redrew only on the controller state and on a page sent).
 * A [StateFlow] drops a value equal to the last one, so an input that changes nothing redraws nothing.
 */
internal fun CoroutineScope.redrawOnMirror(
    mirror: StateFlow<GlassesMirror>,
    changed: () -> Unit,
): Job = launch { mirror.drop(1).collect { changed() } }
