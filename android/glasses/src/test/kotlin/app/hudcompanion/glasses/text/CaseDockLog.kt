// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

/**
 * Driver lines of the operator's log export of APK 5158 (2026-11-15, `glasses-log.jsonl`, line numbers `L<n>`), the
 * glasses in their charging case: a link made through the auth soft wait (READY before any auth answer, no answer of
 * both arms), the right arm's drop at docking (GATT status 8), one failed reconnect (status 133) and the reconnect
 * whose arms answered auth BEFORE the READY line, which stayed CONNECTING for 48 min in that build. Only the driver's
 * own `G2: ` lines are kept (the gate's ALLOW/DENY lines, the probe and our `link:` lines are made by the adapter);
 * addresses, serials, auth bytes and firmware texts are masked in the export already (`<masked>`, `<hex>`).
 */
internal object CaseDockLog {
    /** L1337-L1448 of the export, driver lines only. */
    val softWaitLink: List<String> =
        listOf(
            "G2: connectById(bonded)", // L1337
            "G2: startScan()", // L1338
            "G2: connect-api=NEW", // L1340
            "G2: connect-api=NEW", // L1341
            "G2: gatt-state RIGHT status=0 newState=2", // L1342
            "G2: gatt-state LEFT status=0 newState=2", // L1343
            "G2: Connected to LEFT: <masked>", // L1344
            "G2: Connected to RIGHT: <masked>", // L1345
            "G2: onMtuChanged LEFT mtu=247 status=0", // L1346
            "G2: cccd-write next", // L1364
            "G2: LEFT initialized", // L1375
            "G2: cccd-done LEFT <hex> status=0", // L1376
            "G2: cccd-write next", // L1377
            "G2: cccd-done LEFT <hex> status=0", // L1378
            "G2: cccd-write next", // L1379
            "G2: cccd-done LEFT <hex> status=0", // L1380
            "G2: onMtuChanged RIGHT mtu=247 status=0", // L1381
            "G2: cccd-write next", // L1399
            "G2: RIGHT initialized", // L1410
            "G2: Both sides initialized, starting auth sequence", // L1411
            "G2: Running auth sequence", // L1412
            "G2: Authentication response: <masked>", // L1416
            "G2: cccd-done RIGHT <hex> status=0", // L1417
            "G2: cccd-write next", // L1418
            "G2: Authentication response: <masked>", // L1419
            "G2: cccd-done RIGHT <hex> status=0", // L1421
            "G2: cccd-write next", // L1422
            "G2: Sent onboarding skip (FINISH)", // L1426
            "G2: Disabled Hey Even wakeword", // L1435
            "G2: Sent full Even-compatible init sequence", // L1436
            "G2: Auth sequence complete, glasses ready", // L1437
            "G2: connectController - no MAC address found", // L1438
            "G2: Requested device info (battery/version)", // L1440
            "G2: sendCalendarEvents -- 0 events", // L1441
            "G2: cccd-done RIGHT <hex> status=0", // L1446
            "G2: Left firmware: <masked>", // L1447
            "G2: Right firmware: <masked>", // L1448
        )

    /** L13606-L13615: the right arm drops (status 8), the first reconnect fails (status 133). */
    val rightArmDrop: List<String> =
        listOf(
            "G2: gatt-state RIGHT status=8 newState=0", // L13606
            "G2: Disconnected RIGHT", // L13607
            "G2: connectById(bonded)", // L13610
            "G2: startScan()", // L13611
            "G2: connect-api=NEW", // L13613
            "G2: gatt-state RIGHT status=133 newState=0", // L13614
            "G2: Disconnected RIGHT", // L13615
        )

    /** L13620-L13695: the reconnect of 18:10:04, both arms authenticated 468 ms before the READY line. */
    val reconnect: List<String> =
        listOf(
            "G2: connectById(bonded)", // L13620
            "G2: startScan()", // L13621
            "G2: connect-api=NEW", // L13623
            "G2: gatt-state RIGHT status=0 newState=2", // L13624
            "G2: Connected to RIGHT: <masked>", // L13625
            "G2: onMtuChanged RIGHT mtu=247 status=0", // L13626
            "G2: cccd-write next", // L13644
            "G2: RIGHT initialized", // L13655
            "G2: Both sides initialized, starting auth sequence", // L13656
            "G2: Running auth sequence", // L13657
            "G2: cccd-done RIGHT <hex> status=0", // L13660
            "G2: cccd-write next", // L13661
            "G2: cccd-done RIGHT <hex> status=0", // L13662
            "G2: cccd-write next", // L13663
            "G2: cccd-done RIGHT <hex> status=0", // L13664
            "G2: Authentication response: <masked>", // L13666
            "G2: Authentication response: <masked>", // L13667
            "G2: Authentication response: <masked>", // L13668
            "G2: Authentication response: <masked>", // L13669
            "G2: Both sides authenticated, setting fully booted and connected", // L13670
            "G2: Sent onboarding skip (FINISH)", // L13677
            "G2: Disabled Hey Even wakeword", // L13686
            "G2: Sent full Even-compatible init sequence", // L13687
            "G2: Auth sequence complete, glasses ready", // L13688
            "G2: connectController - no MAC address found", // L13689
            "G2: Requested device info (battery/version)", // L13691
            "G2: sendCalendarEvents -- 0 events", // L13692
            "G2: Left firmware: <masked>", // L13695
        )
}
