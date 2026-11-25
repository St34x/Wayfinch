// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

/** `display.clock_24h`: follow the phone's system setting, or force 24 h (`ON`) or 12 h (`OFF`). */
public enum class Clock24h { SYSTEM, ON, OFF }

/** `dashboard.face_side`: the side of the glasses page that holds the face. */
public enum class FaceSide { LEFT, RIGHT }

/** `talk.after_answer`: whether the microphone opens again by itself after an answer (`LISTEN`) or on a press. */
public enum class AfterAnswer { LISTEN, PRESS }

/** `widget.empty_mode`: with no entry of ours, hide the right part of the dashboard (`HIDE`) or show `No tasks`. */
public enum class WidgetEmptyMode { HIDE, NO_TASKS }

/**
 * `voice.follow_up_rearm`: when the phone puts the Even AI window back to listening after an answer (ENTER again):
 * after the glasses' STREAM_COMPLETE (`AFTER_COMPLETE`), on his first words (`ON_WORDS`), or never (`OFF`).
 */
public enum class FollowUpRearm { AFTER_COMPLETE, ON_WORDS, OFF }

/** One typed settings key: its dotted [name] and the value it reads when nothing is stored ([default]). */
public class SettingKey<T> internal constructor(
    public val name: String,
    internal val codec: SettingCodec<T>,
) {
    public val default: T get() = codec.default
}
