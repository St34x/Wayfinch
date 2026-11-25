// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import app.hudcompanion.R
import app.hudcompanion.hermeslink.link.ReplyChannelLane
import app.hudcompanion.hermeslink.link.ReplyChannels
import app.hudcompanion.shell.kit.KitSettingRow
import app.hudcompanion.shell.kit.KitSettingRowSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.SettingBinding
import app.hudcompanion.shell.kit.SettingRowForm
import app.hudcompanion.weather.WeatherLinks
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Replies row needs of the link's reply-channel lane: its state and the set (the lane's own API). */
internal interface RepliesLane {
    val state: StateFlow<ReplyChannels>

    fun set(platform: String)
}

/** The link's [ReplyChannelLane] as the [RepliesLane] the row reads; the answer of a set is the next `state`. */
internal fun ReplyChannelLane.asReplies(): RepliesLane = LinkReplies(this)

private class LinkReplies(
    private val lane: ReplyChannelLane,
) : RepliesLane {
    override val state: StateFlow<ReplyChannels> get() = lane.state

    override fun set(platform: String) = lane.set(platform)
}

/** One row of the sheet: the channel id [platform] (`glasses` is the app) and the [label] it shows. */
internal data class ReplyChoice(
    val platform: String,
    val label: String,
)

/**
 * What the Replies row and its sheet show (spec reply-channel section 6): the last `reply.channel` of this app run
 * ([ReplyChannels]; nothing is stored on the phone). [label] is the value of the row, [live] whether the row may be
 * used, [choices] and [selected] the sheet, [pick] the one thing a tap does: send the set. The model never changes its
 * value itself; it follows the state of the lane, which changes only on the server's confirming frame.
 */
internal class RepliesModel(
    private val appLabel: String,
    private val find: () -> RepliesLane?,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    @Volatile private var lane: RepliesLane? = null

    @Volatile private var now = ReplyChannels()

    /** True only while the connection that sent the last `reply.channel` is up. */
    val live: Boolean get() = now.live

    /** The label of `current` (`App` for `glasses`); null before the first `reply.channel` of this app run. */
    fun label(): String? =
        now.current?.let { current ->
            if (current == APP_ID) appLabel else now.channels.firstOrNull { it.platform == current }?.label
        }

    /** `App` first, then the channels in the server's order. */
    fun choices(): List<ReplyChoice> =
        listOf(ReplyChoice(APP_ID, appLabel)) + now.channels.map { ReplyChoice(it.platform, it.label) }

    /** The index in [choices] of the current channel, or null when there is none. */
    fun selected(): Int? = choices().indexOfFirst { it.platform == now.current }.takeIf { it >= 0 }

    /** Asks the server for [platform]; nothing changes here until its `reply.channel` says so. */
    fun pick(platform: String) {
        lane?.set(platform)
    }

    /** Follows the lane (found off the main thread) and calls [onChange] on every state; close the result to stop. */
    fun listen(onChange: () -> Unit): AutoCloseable {
        val job =
            scope.launch {
                val found = lane ?: withContext(io) { find() }
                lane = found
                found?.state?.collect {
                    now = it
                    onChange()
                }
            }
        return AutoCloseable { job.cancel() }
    }

    private companion object {
        /** The channel id of the app itself (protocol: `glasses`). */
        private const val APP_ID = "glasses"
    }
}

/** The Settings > Assistant row `Replies` (KitSettingRow + SettingRowForm.Value, the Notifications row's pattern). */
internal object RepliesRow {
    /** The row over [model]: its value is [RepliesModel.label], a tap opens the sheet, disabled while not live. */
    fun build(
        context: Context,
        style: KitStyle,
        model: RepliesModel,
    ): ListRow {
        lateinit var row: KitSettingRow<String>
        val binding =
            SettingBinding.live(
                read = model::label,
                write = { false },
                listen = { onChange ->
                    model.listen {
                        onChange()
                        row.post { row.isEnabled = model.live }
                    }
                },
            )
        val form = SettingRowForm.Value<String>({ it }) { repliesSheet(context, style, model).show() }
        val spec = KitSettingRowSpec(context.getString(R.string.app_replies_title), binding, form)
        row = KitSettingRow(context, style, spec)
        row.isEnabled = false // not live until the link says so
        return row
    }

    /** The model over the live link: the weather lane's one build-type seam gives the link (release: none). */
    fun of(context: Context): RepliesModel {
        val app = context.applicationContext
        return RepliesModel(
            appLabel = context.getString(R.string.app_replies_app),
            find = { WeatherLinks.of(app)()?.replyChannel?.asReplies() },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
        )
    }
}
