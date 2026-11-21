// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.deviceToServerTypes
import app.hudcompanion.protocol.generated.serverToDeviceTypes

/**
 * The directions of each frame type: the generated sets (one source with the schema) as a table; the README's
 * "Message types" column and the fixtures' `dir` are checked against it. A type without a row is refused.
 */
internal val typeDirections: Map<String, Set<Direction>> =
    (deviceToServerTypes + serverToDeviceTypes).associateWith { type ->
        setOfNotNull(
            Direction.D2S.takeIf { type in deviceToServerTypes },
            Direction.S2D.takeIf { type in serverToDeviceTypes },
        )
    }
