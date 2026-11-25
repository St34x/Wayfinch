// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

/**
 * The charging case as the glasses report it on service `0x81`: `GlassesCaseDataPackage` command 1 (CASE_INFO), its
 * field 3 `GlassesCaseInfo {soc=1, chargeStatus=2, lidStatus=3, inCaseStatus=4, errorCode=5}` (even-g2-protocol
 * `device/device.py:484-496` and open-g2-hub `lib/protocol/device.dart:320-336`, MIT; Faceclaw
 * `BleProtocol.kt:1685-1708`, GPL-3.0, read only). The right temple pushes one on every change while docked. proto3
 * leaves a zero field out, so a left-out flag is 0.
 *
 * @property caseBattery the case's own charge 0..100 (soc). proto3 leaves a zero soc out, so a frame that reports
 *   [inCase] without soc is 0; null = no reading (not reported in the case and no soc, or a soc above 100).
 * @property charging chargeStatus != 0 (Faceclaw: the case itself on USB). The glasses' own charging is settings field
 *   13, [GlassesEvent.Battery.charging].
 * @property lidRaw lidStatus as sent (0 when left out). Its meaning is NOT settled: 1 = open (even-g2-protocol,
 *   inferred) against 1 = closed (Faceclaw); it needs a check on the glasses, so nothing reads it as open or closed.
 * @property inCase inCaseStatus != 0: the glasses sit in the case.
 * @property error errorCode, 0 = success.
 */
public data class CaseInfo(
    val caseBattery: Int?,
    val charging: Boolean,
    val lidRaw: Int,
    val inCase: Boolean,
    val error: Int,
) : GlassesEvent
