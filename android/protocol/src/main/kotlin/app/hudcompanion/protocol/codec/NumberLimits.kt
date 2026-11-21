// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

/**
 * `type:path` -> the closed range of a `number` field: the `minimum` and `maximum` of the schema (a test compares the
 * two). The generated types carry such a field as a `Double` without its bounds, so the codec checks them here; the
 * integer fields keep theirs in the generated `@WireInteger`.
 */
@Suppress("MagicNumber") // the numbers are the data of the table
internal val numberLimits: Map<String, ClosedFloatingPointRange<Double>> =
    mapOf(
        "weather.request:lat" to -90.0..90.0,
        "weather.request:lon" to -180.0..180.0,
        "weather.current:temp_c" to -100.0..100.0,
        "weather.current:min_c" to -100.0..100.0,
        "weather.current:max_c" to -100.0..100.0,
    )
