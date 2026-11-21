// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.state.GlassesMirror
import app.hudcompanion.state.GlassesMirrorHolder
import app.hudcompanion.state.GlassesMirrorInput.Battery
import app.hudcompanion.state.GlassesMirrorInput.WidgetsSent
import app.hudcompanion.state.GlassesState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

private typealias Watch = CoroutineScope.(StateFlow<GlassesMirror>, () -> Unit) -> Job

/**
 * GS-4, the Home redraw on the glasses mirror ([redrawOnMirror]): the found bug was that Home did not redraw when
 * only the battery changed (it redrew on the controller state and on a page sent only). A battery change alone, a
 * widget text and any other field now redraw once each; an input that changes nothing does not; a planted watch on
 * one field only (the link) is caught by the same oracle.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MirrorWatchTest {
    private val start = GlassesMirror(link = GlassesState.G5_CONNECTED)

    /** How often [watch] redraws for: battery 80, the same again, battery 79, then one widget text. */
    private fun TestScope.redraws(watch: Watch): List<Int> {
        val holder = GlassesMirrorHolder(start)
        var count = 0
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val job = scope.watch(holder.mirror) { count++ }
        val seen = mutableListOf<Int>()
        listOf(Battery(80, false, 1), Battery(80, false, 1), Battery(79, false, 2), WidgetsSent(listOf("w"), 3))
            .forEach { input ->
                holder.apply(input)
                runCurrent()
                seen += count
            }
        job.cancel()
        return seen
    }

    @Test
    fun `a battery change alone redraws Home, an input that changes nothing does not`() =
        runTest {
            assertEquals(listOf(1, 1, 2, 3), redraws { mirror, changed -> redrawOnMirror(mirror, changed) })
        }

    @Test
    fun `nothing redraws before the first change - the value shown now is not a change`() =
        runTest {
            val holder = GlassesMirrorHolder(start)
            var count = 0
            val job = CoroutineScope(UnconfinedTestDispatcher(testScheduler)).redrawOnMirror(holder.mirror) { count++ }
            runCurrent()
            assertEquals(0, count)
            job.cancel()
        }

    @Test
    fun `planted - a watch on the link field only misses the battery change and is caught`() =
        runTest {
            val linkOnly: Watch = { mirror, changed ->
                launch {
                    mirror
                        .map { it.link }
                        .distinctUntilChanged()
                        .drop(1)
                        .collect { changed() }
                }
            }
            val seen = redraws(linkOnly)
            assertEquals(listOf(0, 0, 0, 0), seen, "the planted watch never redraws on a battery change")
            assertNotEquals(listOf(1, 1, 2, 3), seen, "the oracle rejects it")
        }
}
