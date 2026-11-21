// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

/**
 * What one `msg.in` send to a chosen lane did: [Sent] with the id of its first frame (the `corr` of a lane refusal
 * and of the answer), [NotConnected] when no `welcome` is current or a part did not go out, or [LaneNotEnrolled]
 * when the lane asked for is not in the live connection's `welcome.lanes`: then no frame left at all.
 */
public sealed interface LinkSend {
    public data class Sent(
        public val id: String,
    ) : LinkSend

    public data object NotConnected : LinkSend

    public data object LaneNotEnrolled : LinkSend
}
