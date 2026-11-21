// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

/**
 * The host a hand-built `Parsed` carries for [origin]: the host exactly as written, as the parser sets it. Exact for
 * an origin the parser gives (`https://<host>[:<port>]`); for any other text a placeholder that the origin check
 * refuses first.
 */
internal fun originHost(origin: String): String = origin.substringAfter("://").substringBefore(':')
