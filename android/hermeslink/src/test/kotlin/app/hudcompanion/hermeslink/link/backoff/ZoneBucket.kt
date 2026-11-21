// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.backoff

import java.time.Duration
import java.time.Instant

/**
 * A token-bucket model of the edge zone `glasses_ws_fp` (T1.33: 30 requests a minute, burst 10, `limit_req_status
 * 429`): [perMinute] tokens a minute flow in, at most [burst] are kept, the bucket starts full, and an attempt that
 * finds less than one token is rejected. Test code only (T1.24g): it checks the reconnect policy, nothing calls it in
 * production. Kept in milliseconds of credit: one attempt costs `60 000 / perMinute` ms.
 */
class ZoneBucket(
    perMinute: Int = 30,
    private val burst: Int = 10,
) {
    private val cost = Duration.ofMinutes(1).toMillis() / perMinute
    private var credit = burst * cost
    private var last: Instant? = null

    var taken = 0
        private set
    var rejected = 0
        private set

    /** One attempt at [at] (never earlier than the last one): true if the zone lets it through. */
    fun take(at: Instant): Boolean {
        last?.let { credit = minOf(burst * cost, credit + Duration.between(it, at).toMillis()) }
        last = at
        val passes = credit >= cost
        if (passes) {
            credit -= cost
            taken++
        } else {
            rejected++
        }
        return passes
    }
}
