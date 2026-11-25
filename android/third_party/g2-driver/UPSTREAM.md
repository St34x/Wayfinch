<!-- SPDX-License-Identifier: Apache-2.0 -->
# UPSTREAM — provenance of the vendored G2 driver

This folder holds a copy of the open-source driver layer for Even Realities G2 glasses, imported from the upstream
project below, pinned to one commit. It is code under another copyright holder: the upstream `LICENSE` stays next to it
unchanged, every copied file says where it came from, and every change we make is logged here.

## Upstream

| Field | Value |
|---|---|
| Repository | https://github.com/Mentra-Community/MentraOS |
| Branch of the pin | `dev` (the upstream default branch at an earlier time; not re-checked: the local checkout used for the import is detached) |
| Pinned commit | `51f16163a8ab363ede97f635fbad05bbd780c451` (2026-10-04 12:45 -0700) |
| Tag of that commit | `mentra-v3.3.0-dev.595` (not re-checked: the local checkout used for the import holds no tags) |
| Licence | Apache-2.0 (root `LICENSE` and the module `LICENSE` at the pin) |
| NOTICE | none in the upstream module at the pin; none is shipped here |
| Source of this import | a local read-only checkout of the pinned commit; nothing was fetched or cloned for the import |

## Machine-read fields

`tools/upstream-sync/verify-import.sh` reads exactly these lines and the table below. Keep them one per line.

```
upstream-commit: 51f16163a8ab363ede97f635fbad05bbd780c451
upstream-prefix: com.mentra.bluetoothsdk
our-prefix: app.hudcompanion.g2driver
author-line: The Wayfinch Authors
```

## Files

Paths in the first column are relative to this folder. `source` = a Kotlin file with two header lines and the prefix
rewrite; `verbatim` = byte-identical to the upstream blob. The sha256 is that of the **upstream blob** at the pinned
commit (what `git show <commit>:<path>` prints), not of our file.

| Our file | Upstream path | Kind | sha256 of the upstream blob |
|---|---|---|---|
| `src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt` | `mobile/modules/bluetooth-sdk/android/src/main/java/com/mentra/bluetoothsdk/sgcs/G2.kt` | source | `0ee59c4e887db96f5028e68fb8ed2b61cf161c48d6d2a6ed7c56a8b3bd211216` |
| `src/main/kotlin/app/hudcompanion/g2driver/utils/G2Text.kt` | `mobile/modules/bluetooth-sdk/android/src/main/java/com/mentra/bluetoothsdk/utils/G2Text.kt` | source | `5774ca6efc60574ba8ed0633a63e1b84a4beab11a8431cb2e423cb0dfe320fe6` |
| `src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2SerialResolution.kt` | `mobile/modules/bluetooth-sdk/android/src/main/java/com/mentra/bluetoothsdk/sgcs/G2SerialResolution.kt` | source | `e6a18aa0a709dd7d1a78228c33f6d0653e8b2b005169fcfac1851a73acc216f2` |
| `LICENSE` | `mobile/modules/bluetooth-sdk/LICENSE` | verbatim | `f88b29454af2590b3d735acb60a9270b805b6eb49e19dc24dac0de17b070cd87` |
| `src/main/kotlin/app/hudcompanion/g2driver/sgcs/EvenFileService.kt` | `mobile/modules/bluetooth-sdk/android/src/main/java/com/mentra/bluetoothsdk/sgcs/EvenFileService.kt` | source | `83a21b3df608336ab3d7db39b7a3fbcdb9f666f5167f5b0dc79b9075414564f8` |
| `src/main/kotlin/app/hudcompanion/g2driver/sgcs/EvenNotificationProtocol.kt` | `mobile/modules/bluetooth-sdk/android/src/main/java/com/mentra/bluetoothsdk/sgcs/EvenNotificationProtocol.kt` | source | `edfee0f1ef6a0d220bd41eb712c2b79355c5e1893c9f35d1ae3c9c790e3e97da` |

Not copied, on purpose: the rest of the upstream module (device manager, stores, bridge, SDK facade, analytics,
services, other devices, OTA, photo, speech, the module manifest with its permissions and foreground-service types) and
the upstream tests. The five Kotlin files reference some of those classes (`Bridge`, `DeviceStore`, `DeviceManager`,
`SGCManager`, `PhotoRequest`, `NativeNotification*`, `DeviceTypes`, `NotificationIds`, ...); the
module stands in for them with the host shims listed under "Host shims" below, which is why it compiles. Upstream's
`NotificationIds.kt` is not copied either: its ids restart with each driver instance and stop at 9999, so after an app
restart it would hand out ids the glasses still hold; the shim `NotificationIds` (in `sgcs/FileShims.kt`) replaces it.

## Package mapping

One prefix substitution, in both directions, applied to `package` and `import` lines only:

| | Prefix |
|---|---|
| upstream | `com.mentra.bluetoothsdk` |
| ours | `app.hudcompanion.g2driver` |

Sub-packages are kept (`.sgcs`, `.utils`), so the reverse mapping restores the upstream bytes exactly. The upstream
prefix occurs nowhere else in the five files at the pin (checked at import). If the application base package changes,
the "ours" prefix, the folder names under `src/main/kotlin/` and the `our-prefix:` line change in the same commit.

## Header lines

The import adds exactly two lines at the top of each `source` file and no other text:

```
// SPDX-License-Identifier: Apache-2.0
// Copied from <upstream path>@<pinned commit>; modified by The Wayfinch Authors (see UPSTREAM.md)
```

The upstream files carry no copyright or licence header of their own at the pin (line 1 is `package ...`). If a later
sync brings one in, it stays verbatim below these two lines.

## Verifying the import

`sh tools/upstream-sync/verify-import.sh` (offline; `make check-upstream-import` runs it together with
`tools/upstream-sync/tests/test_verify_import.sh`, which plants one defect per case): per file, checks the two header
lines, fails when the upstream prefix is still anywhere in our file, reverses the hunks of the block "Machine-read
hunks" below (each must match our text exactly and sit at the upstream line it names), reverses the package mapping,
and compares the sha256 with the table; `LICENSE` is compared as is. It also checks that the module holds exactly the
listed files, the host shims of the table under "Host shims", `UPSTREAM.md` and `build.gradle.kts` (entries of any
type; a symbolic link fails); `src/test/`, `src/androidTest/`, `gradle.lockfile` and `lint-baseline.xml` are ours and not listed. So a
change to a copied file that is not a listed hunk, and a file that is not a listed shim, fail the check. `--upstream
<dir>` additionally compares each recorded sha256 with `git -C <dir> show <commit>:<path>` of a local checkout of the
upstream project (read-only; the script never fetches). `--rev <commit>` reads our files from that commit instead of
the work tree. `UPSTREAM_IMPORT_REV` in `mk/upstream-sync.mk` stays empty: the work tree is checked through the hunks.

## Re-sync steps (mapping applied)

1. Get the new upstream state into a local checkout.
2. `git -C <checkout> diff <pinned commit>..<new commit> -- <the five upstream paths and LICENSE>`; list the hunks and
   classify each (protocol or firmware fix, display fix, audio fix, upstream UI or global plumbing to ignore, other
   device to ignore). A licence change is a stop: escalate before anything else.
3. In each hunk apply the mapping to `package`, `import` and fully-qualified names (`com.mentra.bluetoothsdk` to
   `app.hudcompanion.g2driver`), then port only the relevant hunks onto our modified files. Never copy a whole file over
   our modifications.
4. Log each ported hunk below with the upstream commit id and update the block "Machine-read hunks"; bump the pinned commit, the tag and the hashes in the table
   (the table keeps upstream-blob hashes); re-run the module's tests and the project gates.

## Modification log

| Commit | Change |
|---|---|
| import | Files copied from the pinned commit; two header lines added per Kotlin file; `package`/`import` prefix rewritten by the mapping; `LICENSE` copied unchanged. No other change. |
| T1.313, `sgcs/G2.kt` only | Two log-only hunks, each replacing one existing line in place, so no line number after them moves. L1, upstream line 4391 (ours 4393), in `createGattCallback.onConnectionStateChange`: `mainHandler.post {` becomes `Bridge.log("G2: gatt-state $side status=$status newState=$newState"); mainHandler.post {` (every state callback, connected or not, is logged on the Bluetooth thread before the post and its stale-client check; the lines inside the post are unchanged). L2, upstream line 4487 (ours 4489), in `onServicesDiscovered`: `if (status != BluetoothGatt.GATT_SUCCESS) return` becomes `if (status != BluetoothGatt.GATT_SUCCESS) { Bridge.log("G2: services $side status=$status"); return }` (a failed service discovery was dropped silently). Neither line holds an address or a serial (`$side` is LEFT or RIGHT) and no behaviour changes. `G2Text.kt` and `G2SerialResolution.kt` are unchanged. |
| T1.314, `sgcs/G2.kt` only | Behaviour hunks, each replacing existing lines in place (no import added, fully qualified names instead, so no line number moves). H1, upstream line 1209, top of `G2SendManager.buildPackets`: `val sid = nextSyncId()` becomes `if (!app.hudcompanion.g2driver.DriverHooks.frameGate(serviceId, payload)) return emptyList(); val sid = nextSyncId()`. Every write passes this method (`EvenBLETransport.buildPackets` has this one caller), so one gate covers all; with no gate installed `DriverHooks.gate` denies everything, a denied frame builds no packet and `sendToGlasses` sends nothing. H2, upstream lines 4256, 4262, 4320-4321: the four `connectGatt(context, false, cb)` calls (left and right in `startScan`, left and right in `connectByAddress`) become `app.hudcompanion.g2driver.GattConnect.connect(device, context, cb)`. H3, upstream lines 3711 and 3713, in `disconnect()`: `leftGatt?.close()` becomes `leftGatt?.close(); leftGatt = null`, `rightGatt?.close()` becomes `rightGatt?.close(); rightGatt = null`. Upstream `disconnect()` closes both clients but keeps the fields; only the DISCONNECTED callback (which returns early while `isDisconnecting`) and `forget()` null them, so a second `connectById` after a try with no link found both fields non-null, `startScan` connected neither arm and stopped the scan. Readers of the fields after the null: the posted body of `onScanResult` (connects an arm whose field is null: what a retry needs; it has no `isDisconnecting` check and `disconnect()` does not recall queued scan results, hence the connect veto of H4); the pairing-timeout runnable (`leftGatt != null && rightGatt == null` no longer raises a pair failure after a Disconnect); the name reads (return an empty string or the other arm's name); writes fail in both versions (the closed client rejects them, `writeTo` returns on null); a late callback of the closed client is dropped by `gatt !== leftGatt`. H4, upstream lines 3703 and 3679: `isDisconnecting = true` in `disconnect()` gets `; app.hudcompanion.g2driver.DriverHooks.linkClosed = true` and `DEVICE_SEARCH_ID = id` in `connectById` gets `; app.hudcompanion.g2driver.DriverHooks.linkClosed = false`: the process-wide connect veto is raised before anything else in `disconnect()` and lowered only by the next `connectById`, so a scan result that the driver queued before the final Disconnect opens no GATT client. |
| T1.89, `sgcs/G2.kt` only, 2026-11-03 | One behaviour hunk, replacing one line in place (no line number moves). P1, upstream line 2857 (ours 2859), in `addImageContainer`: `val evicted = imageContainers.removeAt(0)` becomes `val evicted = imageContainers.removeAt(imageContainers.indexOfFirst { it.bmpData.isEmpty() }.coerceAtLeast(0))`. Why: a removed or moved scene image only blanks its container (empty `bmpData`; the three blankers are `applySceneRemove`, `applySceneBitmap` and `clearDisplay`, the last blanking every container and keeping the scene mapping), and blanks leave the list only at the next page create (`retainAll` in the page build); a new image added while the 4-container pool is full evicted index 0, the oldest container, even when it was a live tile and a blank sat further down, so a relayout that dropped two tiles and then added one lost a kept tile. Now a full pool evicts the first blanked container and falls back to index 0 only when none is blank; with no blank in the list nothing changes, and the text pool is unchanged (a removed text container leaves the list at once). The log line still says "oldest". Firmware acceptance of the new container order is **unverified on hardware** (check: S43 / DS-SYS-2 one-step check; if it fails, this hunk is reverted and `G2Page` callers keep a hard call order instead). Test: `PageDriverRunTest` of `android/glasses` (real driver, fake GATT). |
| T1.364, `sgcs/G2.kt` only, 2026-11-10 | One behaviour hunk, replacing one line in place (no import, a fully qualified name, no line number moves). H5, upstream line 5045 (ours 5047), in `handleTouchEvent` (only caller: the `OS_NOTIFY_EVENT_TO_APP` branch, after its 250 ms debounce): the unknown-event log line gets `; app.hudcompanion.g2driver.Bridge.sendSysEvent(normalType, eventSource, timestamp)`, so the sys events `OsEventType` does not know (hold reached 9, release 10) reach `DriverHooks.Listener.sysEvent` as typed values; before, they existed only as log text, which also carries nearby devices' advertised names. The log line is unchanged. Tests: `SysEventSeamTest` (shim), `SysEventDriverRunTest` of `android/glasses` (real driver). |
| T1.424, `sgcs/G2.kt` only, 2026-11-10 | Two bounds hunks on the notification readers, each replacing one line in place (no import, no line number moves; SEC-364 S1). B1, upstream line 255 (ours 257), in `ProtobufReader.readBytes`: `if (offset + len > data.size) return null` becomes `if (len < 0 \|\| len > data.size - offset) return null`. A length varint of 2^31 or more turns into a negative `len` (and one near `Int.MAX_VALUE` overflows `offset + len`), the old check passed and `copyOfRange` threw `IllegalArgumentException`. B2, upstream line 1245 (ours 1247), in `G2ReceiveManager.handlePacket`: `val payload = rawData.copyOfRange(8, payloadEnd)` becomes `if (payloadEnd < 8) return null; val payload = rawData.copyOfRange(8, payloadEnd)`: a last packet with payload length 0 or 1 is shorter than its 2-byte CRC trailer, `payloadEnd` was 6 or 7 and `copyOfRange(8, 6)` threw. Both run in the `mainHandler.post` of `onCharacteristicChanged` (`correlateImageAck` reads `ProtobufReader` on the Bluetooth thread) with no catch, so one malformed notification from the connected glasses killed the app process. Now the field, or the packet, is dropped like every other malformed input there: `parseFields` leaves the field out, `readString` and `handleNotifyData` already return on null, `skipField` ignores the result. A dropped last packet leaves its partial under its sync id, as a lost packet does upstream. Tests: `FrameBoundsTest` (the two SEC frames and the bounds) and `FrameFuzzTest` (2 seeds x 600 frames, no exception) of this module. |
| T1.430a, `sgcs/G2.kt` only, 2026-11-14 | Two hunks in `handleEvenAIResponse` (the inbound `0x07` handler; upstream lines 4775 and 4785-4794; hunk H6). H6a, upstream line 4775 (ours 4777): `val cmd = fields[1] as? Int ?: -1` gets `; app.hudcompanion.g2driver.Bridge.sendEvenAi(payload)`, so every inbound `0x07` payload (CONFIG echoes too) reaches `DriverHooks.nativeAi` as raw bytes, before any log line; nothing else in the handler changes. H6b, upstream lines 4785-4794 (ours 4787): the 10-line `Bridge.log(` of the non-CONFIG branch, which printed `raw=` plus the payload as hex (ASK and REPLY echoes carry his words, SEC-439 C12), becomes one line that logs the command id, the field numbers and the byte count only. This hunk shortens our file by 9 lines, so the ours-number of the H5 hunk below moves from 5047 to 5038 (its upstream line 5045 is unchanged). The CONFIG-echo log line is untouched. Tests: `NativeAiSeamTest` (shim and the two hunks), `NativeAiInboundTest` and `NativeAiDriverRunTest` of `android/glasses` (real driver). |
| T1.450, `sgcs/G2.kt` only, 2026-11-14 | Link hunks, each replacing one line in place (fully qualified names, no line number moves; table in the block below). K1 heartbeats (ours 2016-2098): both timers post on `LinkHooks` (dedicated thread) instead of `mainHandler`, the send itself is posted to the main looper; page heartbeat 0xE0:12 every 4 s (was 10 s) and only while `pageCreated` (our page up), a skip while our page is up but the link is not booted is logged; device keep-alive 0x80:14 every 60 s (was 5 s, right arm only) to the LEFT arm, then 2 s later to the RIGHT arm, plus one battery/info read (0x09:2) every 5th keep-alive (5 min, spec K-11). K2 echo (ours 5126): a keep-alive reply goes to `LinkHooks.echo(side)` (was dropped unseen). K3 auth (ours 5141, 5150): `secAuth=false` goes to `authRefused`, both arms `secAuth=true` to `linkAuthenticated` (the adapter's only CONNECTED signal). K4 one-arm drop (ours 4443-4455, 4470): only the dropped arm's client and fields are cleared (both auth flags still reset: the session restarts and re-auths both arms), the driver's own 30 s re-scan is no longer armed (`armDropped` tells the app, whose policy owns the retry). K5 (ours 4322-4323, extends H2): `connectByAddress` opens a client only for an arm whose client is null, so a retry keeps the live arm. K6 (ours 3744, 4465): the shared GATT op queue is cleared on every drop and every `disconnect()`. K7 (ours 4413, spec B-06): connection priority HIGH is asked before the MTU (`LinkHooks.highFirst`) and the MTU asked is 512 (was 247); the host shim `GattConnect` no longer sets `setAutomaticMtuEnabled`. K8 (ours 4607, 4624): every queued GATT op (each one a CCCD write, `enableNotifications`) and every descriptor answer are logged (`G2: cccd-write next`, `G2: cccd-done <arm> <uuid> status=N`), so the adapter gives each write its own 5 s deadline; `enableNotifications` itself is unchanged. K9 (ours 4322-4323, spec B-04): `connectByAddress` dials the RIGHT arm, then the LEFT arm (was left first), no wait between; the host shim's LEGACY overload now passes `BluetoothDevice.TRANSPORT_LE` (the NEW `BluetoothGattConnectionSettings` overload has no transport option to set; whether it defaults to LE is NOT verified, no Android SDK on the build server). K10 (ours 4569, 4574, spec B-18 / B-15): the arm's callback gets `onCharacteristicWrite` (a completed write, `LinkHooks.wrote` = the arm's `last_tx`, a non-zero status counts `write_fail`) and `onReadRemoteRssi` (`LinkHooks.rssi`, read with each keep-alive by the adapter), both only for the arm's current client; every notification of the current client goes to `LinkHooks.heard` (the arm's `last_rx`; keep-alive echoes included). K11 (ours 5281, 5303, 5309, spec B-11): the device-info reply (0x09 field 12 battery, fields 5/6 firmware versions) goes to `LinkHooks.infoReply` (ends the adapter's 3 s reply wait) and both firmware versions are logged (the upstream lines were commented out; a version string is no address or serial). Not verified on hardware: whether stock firmware answers auth with `secAuth=true` on both arms (else the adapter never reaches CONNECTED and retries), whether 60 s keep-alives are enough without our page. Tests: `LinkHooksTest` (shim, source checks of the hunks), `LinkWatchTest` and `LinkSupervisorTest` of `android/glasses`. |
| T1.458, `sgcs/G2.kt` only, 2026-11-15 | Three arm hunks, each replacing one line in place (fully qualified names, no line number moves). H7, upstream line 4718 (ours 4720), in `handleNotifyData`: `ServiceID.EVEN_AI.value -> handleEvenAIResponse(payload)` becomes a block that first sets `Bridge.evenAiArm = sourceKey` (a per-thread value, read by `Bridge.sendEvenAi` of hunk H6a on the same main-looper call), so the inbound `0x07` sink learns which arm sent the frame (`NativeAiSink.accept(payload, arm)`; the one-argument `accept` stays the default). H8a, upstream line 5340 (ours 5333), in `handleAudioData`: the duplicate-packet branch first calls `DriverHooks.micDuplicate(sourceKey)` (a count per arm, no bytes). H8b, upstream line 5346 (ours 5339): `DeviceManager.getInstance().handleGlassesMicData(audioData, 40)` gets `DriverHooks.micArm = sourceKey; ` in front (per thread: each arm's GATT callbacks may run on their own Bluetooth thread), so `MicSink.packet(data, arm)` knows the arm. No behaviour changes, nothing is logged here (the app's tap and inbound sink write the content-free lines). Tests: `NativeAiSeamTest`, `MicSeamTest` (shim and source checks of the hunks). H9, upstream line 4710 (ours 4712), in `handleNotifyData`: `when (serviceId) {` gets `LinkHooks.inbound(serviceId, payload, sourceKey); ` in front (display-state probe of the glasses-mirror survey of 2026-11-15, its section 7): only the read-only services 0x0D, 0x01, 0x04, 0x0E, 0x81 and 0x09 reach `DriverHooks.probe` (the gate package's `ProbeTap`), which writes one line per frame (hex at most 64 bytes, field numbers; 0x09 command 3 field numbers only). This also logs the 0x0D payloads that the dashboard branch (`08 01 1A 00`, ours line 5260) silently passes over; that branch is unchanged. No behaviour change. Test: `ArmSeamTest`. |
| T1.457, `sgcs/G2.kt` only, 2026-11-15 | Two widget-experiment hunks (spec `widget-v1`, operator order 2026-11-14), each replacing upstream lines in place (fully qualified names, no import, no line number moves). W1, upstream lines 1337-1338 (ours 1339-1340), the two lines of the `G2` `init` block: `type = DeviceTypes.G2` gets `; WidgetHooks.attach(this, EvenHubProto.heartbeatMessage(), { sendManager.nextMagicRandom() }) { serviceId, payload, left -> val packets = sendManager.buildPackets(serviceId = serviceId.toByte(), payload = payload, reserveFlag = true)` and the next line becomes `sendToGlasses(packets, left = left, right = !left) }; hasMic = true`: the one send seam of our widget frames, to ONE arm (right; left only for the reply to a left-arm `0x01` command 3), built by the driver's own `buildPackets`, so the frame gate decides again for every frame; the magic comes from the driver's counter and the heartbeat is the driver's own `0xE0:12` message, unchanged. W2, upstream line 4715 (ours 4717), in `handleNotifyData`: `ServiceID.DASHBOARD.value -> handleDashboardResponse(payload)` becomes `ServiceID.DASHBOARD.value, 0x0C.toByte() -> WidgetHooks.inbound(serviceId, payload, sourceKey)`: every inbound `0x01` and `0x0C` payload goes to our sink with its arm, and the driver's own dashboard handler (its log line of the first 32 bytes and its cmd-4 reply to both arms) no longer runs; `handleDashboardResponse` stays in the file, unused. With W1 the write path has 12 `sendToGlasses` call sites and 14 `sendManager.buildPackets` call sites (were 11 and 13; `GlassesSourceStructureTest` pins both). Not verified on hardware: whether the glasses take these frames on the right arm only. Tests: `WidgetSeamTest` (shim, source checks of both hunks) and the widget tests of `android/glasses` (real driver, fake GATT). |
| T1.461, `sgcs/G2.kt` only, 2026-11-15 | Behaviour hunks, each replacing one line in place (fully qualified names, no line number moves). H10, the mic duplicate check (upstream lines 5330, 5340, 5344; ours 5323, 5333, 5337), in `handleAudioData`: upstream drops a packet whose first 200 bytes equal the last packet of EITHER arm (one `lastAudioFrame` for both, no lock across the two Bluetooth threads), so the logs could not tell a silent right arm from a duplicated one. Now `if (!DriverHooks.micFresh(sourceKey, data)) {` asks the shim with the whole notification: a packet is a duplicate only when its trailer counter (byte 204 of the 205-byte packet, open-g2-hub `lib/protocol/mic_audio.dart:9`, Faceclaw `Lc3PacketFramer.kt:15-36`) repeats the same arm's last counter (a packet without a trailer is never one); the shim first hands every packet's arm and counter to `MicSink.raw` (the app's per-arm counter line, duplicates included) and counts a duplicate with `micDuplicate`. `lastAudioFrame` and its assignment became comment lines; both arms' copies of one packet now reach the app, whose mic tap takes one arm per collect (left first, right after 1 s with no left packet; never mixed). This replaces hunk H8a. H11, upstream line 2078 (ours 2080), in `sendEvenHubHeartbeat`: the `return` of the no-page branch gets `if (LinkHooks.windowBeat(isFullyBooted, pageCreated)) sendEvenHubCommand(...)` in front: while the app's Even AI window is open (`LinkHooks.aiWindow`, set by the app only while its setting `link.native_ai_page_beat` is on) and no page of ours is up, the 4 s page timer sends `08 0C 10 m 72 02 08 00` (0xE0 cmd 12, field 14 `{1: 0}`, fresh magic from the driver's counter) on the right arm (the `sendToGlasses` default), as open-g2-hub `lib/hub/glasses_session.dart:287-299` does from connect; with a page up the page beat is unchanged. Tests: `MicSeamTest`, `ArmSeamTest`, `LinkHooksTest` (shim and source checks of the hunks); `MicArmPickTest`, `MicArmLogTest` of `android/glasses`. |
| T1.462, `sgcs/G2.kt` only, 2026-11-15 | Display-settings hunks, each replacing existing lines in place (fully qualified names, no import, no line number moves), from the display-controls survey of 2026-11-15 (`What must change` items 2 and 4; frames there). H12, upstream lines 650-651 (ours 652-653), in `G2SettingProto.setBrightness`: the builder writes the auto field 1 only for a negative level and the level field 2 only for a level >= 0, so one frame carries ONE value (upstream wrote both into one message, and the firmware keeps only one of them: auto was lost). H13, upstream lines 3302-3307 (ours 3304-3309), in `setBrightness(level, autoMode)`: auto on = the auto frame alone; manual = the auto-0 frame, then the level frame; a negative level = the auto frame only (the app's auto-off switch). H14, upstream line 4094 (ours 4096), `setSilentMode` (an upstream `// TODO` stub): one log line and the frame `{1: 1, 2: magic, 3: {6: {1: on}}}` through `sendG2SettingCommand`. H15, upstream line 3171 (ours 3173), in the delayed body of `showDashboard`: `setDashboardDepthOnly(currentDepth)` becomes one log line; the gate denied that `0x09:1` depth poke by name until this row opened the settings row, and sending it now would set the wearer's distance to the driver's stored 0 on every screen release (`G2PageDriver.closePage`), so the wire stays as it was. H16, upstream line 5288 (ours 5281, extends the T1.450 hunk): the read reply's parsed fields also go to `Bridge.sendSettingsRead` (tags 2 level, 18 auto, 3 height, 4 distance, 14 silent to `DriverHooks.Listener.deviceSettings`). H17, upstream line 5325 (ours 5318), in `parseDeviceSendToApp`: the silent push (cmd 3, field 5.2) also goes to `Bridge.sendSilentPush` after its log line. Tests: `SettingsDriverRunTest`, `SettingsRowTest`, `DriverBuilderFramesTest` of `android/glasses`; `DeviceSettingsSeamTest` of this module. |
| HEADUP-DRV, `sgcs/G2.kt` only, 2026-11-17 | One head-up hunk, replacing one upstream blank line in place (no line number moves), plus the shim change below. H18, upstream line 4087 (ours 4089), the blank line between `setHeadUpAngle` and `getBatteryStatus`: a public `setHeadUpSwitch(on)` with one log line that sends the upstream builder `G2SettingProto.setHeadUpSwitch` (frame `{1: 1, 2: magic, 3: {4: {1: on}}}`, `08 01 10 M 1a 04 22 02 08 <0\|1>`, even-g2-protocol `device/settings.py:188`) through `sendG2SettingCommand`. Upstream calls that builder only from `setHeadUpAngle`, which always sends switch ON before the angle, so head-up could not be turned off; the builder and `setHeadUpAngle` are unchanged. Shim (`Bridge.settingsOf`, `DeviceSettings`; extends H16): the read reply's tags 7 (head-up switch) and 8 (angle, degrees) become `DeviceSettings.headUp` / `headUpAngle`; the glasses leave zero values out, so a reply with tag 1 `setting_type` = 1 (the answer to the driver's basic read, a full snapshot) reads an absent tag 7 or 8 as off / 0, and a message without it (the glasses' own push) leaves an absent tag unknown (null) (even-g2-protocol `device/settings.py:304-323`, `:375`; captured reply `tests/test_g2_device_settings.py:269-276`: tag 8 = 30, no tag 7). The older tags 2, 18, 3, 4 and 14 keep their T1.462 reading. Not verified on hardware: that the firmware takes the switch-off frame and stops the head-up wake. Tests: `DeviceSettingsSeamTest` of this module; `SettingsDriverRunTest`, `SettingsRowTest`, `DriverBuilderFramesTest` of `android/glasses`. |
| NOTIF-COUNT, shim only (`Bridge.settingsOf`, `DeviceSettings`), 2026-11-24 | No `sgcs/G2.kt` hunk: `parseFields` already keeps every varint of the read reply. Extends H16 / HEADUP-DRV: tag 19 (`unread_count`, the glasses' own unread notification count, filled by the firmware's `SVC_ANCC_GetNotifCount`) becomes `DeviceSettings.unread`, with the same absent-tag rule as tags 7 and 8 (0 in a full snapshot with tag 1 = 1, unknown in a push without tag 1). Sources: open-g2-hub `lib/protocol/settings.dart:67`, even-g2-protocol `device/settings.py:99` and its captured reply `tests/test_g2_device_settings.py:63-64` (ends `98 01 01`, tag 19 = 1). Upstream reads fields 12, 13, 5, 6 only. Not verified on hardware: that tag 19 equals the bell number of the vendor Watchface. Tests: `DeviceSettingsSeamTest` of this module; `SettingsDriverRunTest` of `android/glasses`. |
| NF-1, `sgcs/EvenFileService.kt`, `sgcs/EvenNotificationProtocol.kt`, `sgcs/G2.kt`, 2026-11-15 | Notification forwarding, driver part. R1, re-sync: upstream `EvenFileService.kt` (the file upload: START, DATA with the raw bytes on `0xC5`, RESULT_CHECK, each phase acked `[cid][status]`, 15 s ack timeout, a timeout or cancel needs a reconnect) and `EvenNotificationProtocol.kt` (`FileService`: the 93-byte START, path `user/notify_whitelist.json`, file type 1; `NotificationJson`: the nine-key `android_notification` JSON, built by `org.json.JSONObject`) copied from the pinned commit (both unchanged upstream since; `--upstream` compares their hashes); they replace the shims `EvenFileService`, `FileService` and `NotificationJson` of `sgcs/FileShims.kt`, which keeps only `NotificationIds`. N1, in `EvenNotificationProtocol.kt`, upstream lines 99-102 and 105 (ours 101-104, 107): the five string fields pass `NotificationText.fit` with their firmware byte caps (host shim, clean then cut, `…` inside the cap). H18, `G2.kt` upstream line 4961 (ours 4954), in `setFullyConnected`: `restartNotificationSession()` becomes `if (notificationConfig.enabled) restartNotificationSession()`: upstream restarts the notification session on every connect and so sends CTRL with the stored config, enable 0 with the default config; now a connect while notifications are off builds no `0x04` frame at all, and an explicit `configureNativeNotifications` still sends its controls (one CTRL with enable 0 when off). No line number moves. Not verified on hardware: whether the firmware takes the multi-packet `0xC5` data (packets of 236 bytes here, 232 in open-g2-hub). Tests: `NotificationIdsTest`, `NotificationTextTest`, `FileServiceFramesTest`, `FileServiceTransferTest`, `NotificationControlsTest`, `NotificationSourceTest` of this module; `NotificationJsonDeviceTest` (emulator, the platform org.json); `NotifyDriverRunTest` of `android/glasses` (real driver, fake GATT). |
| CASE-STATE, `sgcs/G2.kt` only, 2026-11-15 | One behaviour hunk, replacing one line in place (no import, no line number moves). C1, upstream line 5299 (ours 5292), in `parseDeviceRequestResponse` (the 0x09 reply and push, field 4): `(fields[13] as? Int)?.let { charging ->` becomes `((fields[13] as? Int) ?: 0.takeIf { fields[12] is Int })?.let { charging ->`. proto3 leaves a zero field out, so a settings message that carries the battery (field 12) but no field 13 says "not charging" (even-g2-protocol `device/settings.py:93` `charging [0; 1 in pushes while charging]`, its captured read reply `RX_READ` has field 12 and no field 13); upstream kept the last `isCharging = true` for good once charging had been seen, so the app showed "charging" after charging ended. A message without field 12 changes nothing, as before. The `G2: Charging: <bool>` line now also comes for "false". Not verified on hardware: that every not-charging settings message carries field 12. Test: `CaseSeamTest` (source check of the hunk, and of the `0x81` shim seam). |
| NOTIF-SESSION-HEAL, `sgcs/G2.kt` only, 2026-11-24 | Notification session re-arm, three hunks each replacing one line in place (no import, no line number moves; from the field log of 2026-11-24). Upstream: when the controls start of `restartNotificationSession` ends early (a failed or refused controls write, the right arm's client replaced, `fullyBooted` false), the `finally` closed the item queue but `notificationQueue` kept the closed queue, so every later `sendPhoneNotification` was dropped with `queue_full_or_unavailable` until the next connect or a changed config (seen on his phone: 79 of 79 forwards lost on 2026-11-24 after a link-up whose controls got no answer). N1, upstream line 4038 (ours 4040), in `sendPhoneNotification`: when the session job is not active (a dead start, a COMM_RSP refusal, a start that found the link not booted) the send first calls `restartNotificationSession()` (the same CTRL + whitelist-off frames the connect restart sends today, no new frame) and queues the item in the new session. N2, upstream lines 3998 and 4001 (ours 4000, 4003), the `finally` of the session job: the queue is closed only when a newer session or a stop replaced this one (epoch moved); a session that ended by itself keeps its queue for N1 and reports each item still waiting as `failed` / `session_dead` (was `cancelled` / `session_changed`, which our port reads as a lost link). Not verified on hardware: that a re-sent controls start after a dead link-up is answered. Tests: `NotificationSessionRearmSourceTest`, `NotificationSourceTest` of this module (source checks; `G2` cannot run on the JVM), `GlassesNotificationsTest` of `android/glasses` (the port against a fake dead session). |
| WIDGET-LAYOUT-PROBE, `sgcs/G2.kt` only, 2026-11-20 | Hunk W2 (upstream line 4715, ours 4717) widened in place (no line number moves): the routed services are `ServiceID.DASHBOARD.value, 0x0C.toByte(), 0x1F.toByte()`. Before, an inbound `0x1F` frame (the dashboard layout service `DashboardExtPackage`, even-g2-protocol `widgets/watchface.py:1-65`) fell into the driver's `else` branch, which logged `Unhandled service 31` with up to 32 payload bytes as hex; now it goes to the shim `WidgetHooks.inbound`, which hands it to `WidgetHooks.layout` only (never to the widget `sink`; null = dropped), so the app's log-only probe reads the reply of its read-only info request (cmd 0). No send path changes: the request goes through the W1 seam and the frame gate. Not verified on hardware: that the glasses answer the request at all. Test: `WidgetSeamTest` (the routing and the hunk line). |

## Machine-read hunks

`tools/upstream-sync/verify-import.sh` reverses exactly these hunks before it compares the hash. Per file a
`hunks-file:` line (path relative to this folder), then per hunk a header `@@ ours <N> upstream <M> @@` (N = first
line of the hunk in our file, counting the two header lines; M = the line of the upstream blob that it replaces),
`-` lines (the upstream text) and `+` lines (our text). Update this block in the same change as every hunk of the
log above, and when a re-sync moves a line.

```
hunks-file: src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt
@@ ours 257 upstream 255 @@
-        if (offset + len > data.size) return null
+        if (len < 0 || len > data.size - offset) return null
@@ ours 652 upstream 650 @@
-        brightnessW.writeInt32Field(1, if (autoAdjust) 1 else 0)
-        brightnessW.writeInt32Field(2, level)
+        if (level < 0) brightnessW.writeInt32Field(1, if (autoAdjust) 1 else 0) // T1.462: the auto frame
+        if (level >= 0) brightnessW.writeInt32Field(2, level) // T1.462: the level frame
@@ ours 1211 upstream 1209 @@
-        val sid = nextSyncId()
+        if (!app.hudcompanion.g2driver.DriverHooks.frameGate(serviceId, payload)) return emptyList(); val sid = nextSyncId()
@@ ours 1247 upstream 1245 @@
-        val payload = rawData.copyOfRange(8, payloadEnd)
+        if (payloadEnd < 8) return null; val payload = rawData.copyOfRange(8, payloadEnd)
@@ ours 1339 upstream 1337 @@
-        type = DeviceTypes.G2
-        hasMic = true
+        type = DeviceTypes.G2; app.hudcompanion.g2driver.WidgetHooks.attach(this, EvenHubProto.heartbeatMessage(), { sendManager.nextMagicRandom() }) { serviceId, payload, left -> val packets = sendManager.buildPackets(serviceId = serviceId.toByte(), payload = payload, reserveFlag = true)
+        sendToGlasses(packets, left = left, right = !left) }; hasMic = true
@@ ours 2016 upstream 2014 @@
-                    sendEvenHubHeartbeat()
+                    mainHandler.post { sendEvenHubHeartbeat() }
@@ ours 2017 upstream 2015 @@
-                    mainHandler.postDelayed(this, 10000)
+                    app.hudcompanion.g2driver.LinkHooks.post(this, app.hudcompanion.g2driver.LinkHooks.PAGE_HEARTBEAT_MS)
@@ ours 2021 upstream 2019 @@
-        mainHandler.postDelayed(hbRunnable, 10000)
+        app.hudcompanion.g2driver.LinkHooks.post(hbRunnable, app.hudcompanion.g2driver.LinkHooks.PAGE_HEARTBEAT_MS)
@@ ours 2027 upstream 2025 @@
-                    sendDevSettingsHeartbeat()
+                    mainHandler.post { sendDevSettingsHeartbeat() }
@@ ours 2028 upstream 2026 @@
-                    mainHandler.postDelayed(this, 5000)
+                    app.hudcompanion.g2driver.LinkHooks.post(this, app.hudcompanion.g2driver.LinkHooks.KEEPALIVE_MS)
@@ ours 2032 upstream 2030 @@
-        mainHandler.postDelayed(dsRunnable, 5000)
+        app.hudcompanion.g2driver.LinkHooks.post(dsRunnable, app.hudcompanion.g2driver.LinkHooks.KEEPALIVE_MS)
@@ ours 2058 upstream 2056 @@
-        heartbeatRunnable?.let { mainHandler.removeCallbacks(it) }
+        heartbeatRunnable?.let { app.hudcompanion.g2driver.LinkHooks.cancel(it) }
@@ ours 2060 upstream 2058 @@
-        devSettingsHeartbeatRunnable?.let { mainHandler.removeCallbacks(it) }
+        devSettingsHeartbeatRunnable?.let { app.hudcompanion.g2driver.LinkHooks.cancel(it) }
@@ ours 2079 upstream 2077 @@
-        if (!isFullyBooted) {
+        if (!app.hudcompanion.g2driver.LinkHooks.pageBeat(isFullyBooted, pageCreated)) {
@@ ours 2080 upstream 2078 @@
-            return
+            if (app.hudcompanion.g2driver.LinkHooks.windowBeat(isFullyBooted, pageCreated)) sendEvenHubCommand(EvenHubProto.evenHubMessage(EvenHubCmd.HEARTBEAT, 14, byteArrayOf(0x08, 0x00), sendManager.nextMagicRandom())); return
@@ ours 2094 upstream 2092 @@
-        if (!isFullyBooted) {
+        if (!app.hudcompanion.g2driver.LinkHooks.keepAlive(isFullyBooted, left = true)) {
@@ ours 2098 upstream 2096 @@
-        sendDevSettingsCommand(msg)
+        sendDevSettingsCommand(msg, left = true, right = false); app.hudcompanion.g2driver.LinkHooks.later { mainHandler.post { if (app.hudcompanion.g2driver.LinkHooks.keepAlive(DeviceStore.get("glasses", "fullyBooted") as? Boolean ?: false, left = false)) sendDevSettingsCommand(DevSettingsProto.baseHeartbeat(sendManager.nextMagicRandom())) } }; if (app.hudcompanion.g2driver.LinkHooks.batteryDue()) requestDeviceInfo()
@@ ours 2859 upstream 2857 @@
-            val evicted = imageContainers.removeAt(0)
+            val evicted = imageContainers.removeAt(imageContainers.indexOfFirst { it.bmpData.isEmpty() }.coerceAtLeast(0))
@@ ours 3173 upstream 3171 @@
-            setDashboardDepthOnly(currentDepth)
+            Bridge.log("G2: dashboard depth poke not sent (depth=$currentDepth)")
@@ ours 3304 upstream 3302 @@
-        val msg =
-            G2SettingProto.setBrightness(
-                magicRandom = sendManager.nextMagicRandom(),
-                level = level,
-                autoAdjust = autoMode
-            )
+        // T1.462: one sub-message per frame (the firmware keeps only the last of two). Auto on: the auto
+        // frame alone; manual: auto 0, then the level (a level alone leaves auto on); level < 0: auto only
+        val auto = G2SettingProto.setBrightness(sendManager.nextMagicRandom(), level = -1, autoAdjust = autoMode)
+        sendG2SettingCommand(auto)
+        if (autoMode || level < 0) return
+        val msg = G2SettingProto.setBrightness(sendManager.nextMagicRandom(), level = level, autoAdjust = false)
@@ ours 3681 upstream 3679 @@
-        DEVICE_SEARCH_ID = id
+        DEVICE_SEARCH_ID = id; app.hudcompanion.g2driver.DriverHooks.linkClosed = false
@@ ours 3705 upstream 3703 @@
-        isDisconnecting = true
+        isDisconnecting = true; app.hudcompanion.g2driver.DriverHooks.linkClosed = true
@@ ours 3713 upstream 3711 @@
-        leftGatt?.close()
+        leftGatt?.close(); leftGatt = null
@@ ours 3715 upstream 3713 @@
-        rightGatt?.close()
+        rightGatt?.close(); rightGatt = null
@@ ours 3744 upstream 3742 @@
-        notificationError = ""
+        notificationError = ""; gattOpQueue.clear(); gattOpInProgress = false
@@ ours 4000 upstream 3998 @@
-                queue.close()
+                val dead = epoch == notificationEpoch; if (!dead) queue.close() // hunk N2: a failed start keeps the queue, the next send re-arms
@@ ours 4003 upstream 4001 @@
-                    reportNotification(value, "cancelled", "session_changed")
+                    reportNotification(value, if (dead) "failed" else "cancelled", if (dead) "session_dead" else "session_changed")
@@ ours 4040 upstream 4038 @@
-            } else if (notificationQueue?.trySend(notification)?.isSuccess != true) {
+            } else if ((notificationQueue?.takeIf { notificationJob?.isActive == true } ?: run { restartNotificationSession(); notificationQueue })?.trySend(notification)?.isSuccess != true) { // hunk N1: re-arm a dead session
@@ ours 4089 upstream 4087 @@
-
+    fun setHeadUpSwitch(on: Boolean) { Bridge.log("G2: setHeadUpSwitch($on)"); sendG2SettingCommand(G2SettingProto.setHeadUpSwitch(sendManager.nextMagicRandom(), on)) } // hunk H18 (HEADUP-DRV): the switch frame alone
@@ ours 4096 upstream 4094 @@
-        // TODO: Implement
+        Bridge.log("G2: setSilentMode($enabled)"); val modeW = ProtobufWriter(); modeW.writeInt32Field(1, if (enabled) 1 else 0); val infoW = ProtobufWriter(); infoW.writeMessageField(6, modeW.toByteArray()); val w = ProtobufWriter(); w.writeInt32Field(1, G2SettingCommandId.DEVICE_RECEIVE_INFO.value); w.writeInt32Field(2, sendManager.nextMagicRandom()); w.writeMessageField(3, infoW.toByteArray()); sendG2SettingCommand(w.toByteArray())
@@ ours 4258 upstream 4256 @@
-                                leftGatt = device.connectGatt(context, false, leftGattCallback)
+                                leftGatt = app.hudcompanion.g2driver.GattConnect.connect(device, context, leftGattCallback)
@@ ours 4264 upstream 4262 @@
-                                    device.connectGatt(context, false, rightGattCallback)
+                                    app.hudcompanion.g2driver.GattConnect.connect(device, context, rightGattCallback)
@@ ours 4322 upstream 4320 @@
-            leftGatt = leftDevice.connectGatt(context, false, leftGattCallback)
-            rightGatt = rightDevice.connectGatt(context, false, rightGattCallback)
+            rightGatt = rightGatt ?: app.hudcompanion.g2driver.GattConnect.connect(rightDevice, context, rightGattCallback)
+            leftGatt = leftGatt ?: app.hudcompanion.g2driver.GattConnect.connect(leftDevice, context, leftGattCallback)
@@ ours 4393 upstream 4391 @@
-                mainHandler.post {
+                Bridge.log("G2: gatt-state $side status=$status newState=$newState"); mainHandler.post {
@@ ours 4413 upstream 4411 @@
-                                gatt.requestMtu(247)
+                                app.hudcompanion.g2driver.LinkHooks.highFirst(gatt).requestMtu(app.hudcompanion.g2driver.LinkHooks.MTU_REQUEST)
@@ ours 4443 upstream 4441 @@
-                        leftGatt?.close()
+                        if (side == "LEFT") leftGatt?.close()
@@ ours 4444 upstream 4442 @@
-                        rightGatt?.close()
+                        if (side == "RIGHT") rightGatt?.close()
@@ ours 4445 upstream 4443 @@
-                        leftGatt = null
+                        if (side == "LEFT") leftGatt = null
@@ ours 4446 upstream 4444 @@
-                        rightGatt = null
+                        if (side == "RIGHT") rightGatt = null
@@ ours 4447 upstream 4445 @@
-                        leftInitialized = false
+                        if (side == "LEFT") leftInitialized = false
@@ ours 4448 upstream 4446 @@
-                        rightInitialized = false
+                        if (side == "RIGHT") rightInitialized = false
@@ ours 4449 upstream 4447 @@
-                        leftWriteChar = null
+                        if (side == "LEFT") leftWriteChar = null
@@ ours 4450 upstream 4448 @@
-                        rightWriteChar = null
+                        if (side == "RIGHT") rightWriteChar = null
@@ ours 4451 upstream 4449 @@
-                        leftNotifyChar = null
+                        if (side == "LEFT") leftNotifyChar = null
@@ ours 4452 upstream 4450 @@
-                        rightNotifyChar = null
+                        if (side == "RIGHT") rightNotifyChar = null
@@ ours 4453 upstream 4451 @@
-                        rightFileWriteChar = null
+                        if (side == "RIGHT") rightFileWriteChar = null
@@ ours 4454 upstream 4452 @@
-                        leftAudioChar = null
+                        if (side == "LEFT") leftAudioChar = null
@@ ours 4455 upstream 4453 @@
-                        rightAudioChar = null
+                        if (side == "RIGHT") rightAudioChar = null
@@ ours 4465 upstream 4463 @@
-                        notificationError = ""
+                        notificationError = ""; gattOpQueue.clear(); gattOpInProgress = false
@@ ours 4470 upstream 4468 @@
-                        startReconnectionTimer()
+                        app.hudcompanion.g2driver.LinkHooks.armDropped(side, status)
@@ ours 4489 upstream 4487 @@
-                if (status != BluetoothGatt.GATT_SUCCESS) return
+                if (status != BluetoothGatt.GATT_SUCCESS) { Bridge.log("G2: services $side status=$status"); return }
@@ ours 4569 upstream 4567 @@
-            @Deprecated("Deprecated in API level 33")
+            override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) { if (gatt === (if (side == "LEFT") leftGatt else rightGatt)) app.hudcompanion.g2driver.LinkHooks.wrote(side, status) }; override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) { if (gatt === (if (side == "LEFT") leftGatt else rightGatt)) app.hudcompanion.g2driver.LinkHooks.rssi(side, rssi, status) }; @Deprecated("Deprecated in API level 33")
@@ ours 4574 upstream 4572 @@
-                if (gatt !== (if (side == "LEFT") leftGatt else rightGatt)) return
+                if (gatt !== (if (side == "LEFT") leftGatt else rightGatt)) return; app.hudcompanion.g2driver.LinkHooks.heard(side)
@@ ours 4607 upstream 4605 @@
-                    gattOpInProgress = false
+                    gattOpInProgress = false; Bridge.log("G2: cccd-done $side ${descriptor.characteristic?.uuid} status=$status")
@@ ours 4624 upstream 4622 @@
-        gattOpInProgress = true
+        gattOpInProgress = true; Bridge.log("G2: cccd-write next")
@@ ours 4712 upstream 4710 @@
-        when (serviceId) {
+        app.hudcompanion.g2driver.LinkHooks.inbound(serviceId, payload, sourceKey); when (serviceId) {
@@ ours 4717 upstream 4715 @@
-            ServiceID.DASHBOARD.value -> handleDashboardResponse(payload)
+            ServiceID.DASHBOARD.value, 0x0C.toByte(), 0x1F.toByte() -> app.hudcompanion.g2driver.WidgetHooks.inbound(serviceId, payload, sourceKey)
@@ ours 4720 upstream 4718 @@
-            ServiceID.EVEN_AI.value -> handleEvenAIResponse(payload)
+            ServiceID.EVEN_AI.value -> { app.hudcompanion.g2driver.Bridge.evenAiArm = sourceKey; handleEvenAIResponse(payload) }
@@ ours 4777 upstream 4775 @@
-        val cmd = fields[1] as? Int ?: -1
+        val cmd = fields[1] as? Int ?: -1; app.hudcompanion.g2driver.Bridge.sendEvenAi(payload)
@@ ours 4787 upstream 4785 @@
-            Bridge.log(
-                "G2: EvenAI cmd=$cmd fields=${fields.keys.sorted()} raw=${
-                    payload.joinToString("") {
-                        String.format(
-                            "%02X",
-                            it
-                        )
-                    }
-                }"
-            )
+            Bridge.log("G2: EvenAI cmd=$cmd fields=${fields.keys.sorted()} bytes=${payload.size}")
@@ ours 4954 upstream 4961 @@
-            restartNotificationSession()
+            if (notificationConfig.enabled) restartNotificationSession()
@@ ours 5038 upstream 5045 @@
-                Bridge.log("G2: unknown event type: $sysFields")
+                Bridge.log("G2: unknown event type: $sysFields"); app.hudcompanion.g2driver.Bridge.sendSysEvent(normalType, eventSource, timestamp)
@@ ours 5126 upstream 5133 @@
-        if (cmdValue == DevCfgCommandId.BASE_CONN_HEART_BEAT.value) return
+        if (cmdValue == DevCfgCommandId.BASE_CONN_HEART_BEAT.value) { app.hudcompanion.g2driver.LinkHooks.echo(sourceKey); return }
@@ ours 5141 upstream 5148 @@
-            Bridge.log("G2: Authentication response: $sourceKey secAuth=$secAuthStr")
+            Bridge.log("G2: Authentication response: $sourceKey secAuth=$secAuthStr"); if (secAuth == false) app.hudcompanion.g2driver.LinkHooks.authRefused(sourceKey)
@@ ours 5150 upstream 5157 @@
-                    setFullyConnected()
+                    setFullyConnected(); app.hudcompanion.g2driver.LinkHooks.authenticated()
@@ ours 5281 upstream 5288 @@
-        setFullyConnected()
+        setFullyConnected(); app.hudcompanion.g2driver.LinkHooks.infoReply(); app.hudcompanion.g2driver.Bridge.sendSettingsRead(fields)
@@ ours 5292 upstream 5299 @@
-        (fields[13] as? Int)?.let { charging ->
+        ((fields[13] as? Int) ?: 0.takeIf { fields[12] is Int })?.let { charging ->
@@ ours 5303 upstream 5310 @@
-            // Bridge.log("G2: Left firmware: $leftVersion")
+            Bridge.log("G2: Left firmware: $leftVersion")
@@ ours 5309 upstream 5316 @@
-            // Bridge.log("G2: Right firmware: $rightVersion")
+            Bridge.log("G2: Right firmware: $rightVersion")
@@ ours 5318 upstream 5325 @@
-        (fields[2] as? Int)?.let { silentMode -> Bridge.log("G2: Silent mode: ${silentMode != 0}") }
+        (fields[2] as? Int)?.let { silentMode -> Bridge.log("G2: Silent mode: ${silentMode != 0}"); app.hudcompanion.g2driver.Bridge.sendSilentPush(silentMode != 0) }
@@ ours 5323 upstream 5330 @@
-    private var lastAudioFrame: ByteArray? = null
+    // hunk H10 (T1.461): upstream's `lastAudioFrame` (content compare across both arms) is gone; DriverHooks.micFresh
@@ ours 5333 upstream 5340 @@
-        if (lastAudioFrame?.contentEquals(audioData) == true) {
+        if (!app.hudcompanion.g2driver.DriverHooks.micFresh(sourceKey, data)) {
@@ ours 5337 upstream 5344 @@
-        lastAudioFrame = audioData
+        // hunk H10: the duplicate check is per arm, by the packet counter (both arms may send the same packet)
@@ ours 5339 upstream 5346 @@
-        DeviceManager.getInstance().handleGlassesMicData(audioData, 40)
+        app.hudcompanion.g2driver.DriverHooks.micArm = sourceKey; DeviceManager.getInstance().handleGlassesMicData(audioData, 40)
hunks-file: src/main/kotlin/app/hudcompanion/g2driver/sgcs/EvenNotificationProtocol.kt
@@ ours 101 upstream 99 @@
-                .put("app_identifier", appIdentifier)
-                .put("title", title)
-                .put("subtitle", subtitle)
-                .put("message", message)
+                .put("app_identifier", NotificationText.fit(appIdentifier, NotificationText.APP_ID_BYTES))
+                .put("title", NotificationText.fit(title, NotificationText.TITLE_BYTES))
+                .put("subtitle", NotificationText.fit(subtitle, NotificationText.SUBTITLE_BYTES))
+                .put("message", NotificationText.fit(message, NotificationText.MESSAGE_BYTES))
@@ ours 107 upstream 105 @@
-                .put("display_name", displayName)
+                .put("display_name", NotificationText.fit(displayName, NotificationText.DISPLAY_NAME_BYTES))
```

## Host shims

Each file starts with "Host shim, not upstream code" and an SPDX line; none is derived from upstream text. They sit in
the packages the rewritten imports name. `VendoredScopeTest` and `verify-import.sh` read this table: the module holds
exactly `LICENSE`, `UPSTREAM.md`, `build.gradle.kts`, `gradle.lockfile`, `lint-baseline.xml`, the five source files of
the table above and the files listed here (plus its own tests in `src/test/` and `src/androidTest/`).

| Shim file | Stands in for |
|---|---|
| `src/main/kotlin/app/hudcompanion/g2driver/Bridge.kt` | `Bridge`: `log`, `getContext` and the event emitters, forwarded to the one settable listener of `DriverHooks` (`sendSysEvent`, called by hunk H5, drops a null type); a listener whose `log` throws anything but a `VirtualMachineError` loses that line, and the driver code that logged goes on |
| `src/main/kotlin/app/hudcompanion/g2driver/DriverHooks.kt` | the one persisted integer behind the notification `msg_id`s (`DriverHooks.msgIdStore`, an `interface MsgIdStore` with `read` and `write`: the highest id reserved, 0 = never; set by the app, which persists it; null (default) = no id is issued and every notification transfer fails), with `notificationId(key)` (the id the driver sends for that key, issued now when new; null when none can be issued), `forgetNotification(key)` and `forgetNotifications()` (the key map entries of `sgcs/NotificationIds`, released by the app's send queue). The listener (`DriverHooks.listener`): the driver's log lines and events (battery, discovered device, touch, sys events the driver maps to no gesture (`sysEvent`: hold 9, release 10, raw type and source), pair failure, ...) go out, the application context comes in; with no listener the events are dropped. Also the inbound `0x07` sink (`DriverHooks.nativeAi`, a `fun interface NativeAiSink` taking the raw payload; null = dropped; `Bridge.sendEvenAi`, called by hunk H6a, loses the frame when the sink throws anything but a `VirtualMachineError`). Also the frame gate (`DriverHooks.gate`, default: deny everything; `frameGate` denies when the gate throws anything but a `VirtualMachineError` (that goes on) and logs one line with the service id and the payload length, never payload bytes), the connect mode, the background-connect flag `autoConnect` (spec B-34, set by the app; default false) and the process-wide connect veto flag `linkClosed` (raised by `disconnect()` and by a new `G2GlassesText` before it builds its driver). `Listener.owns(callback)` (default: false, no callback owned: fail closed) says whether a GATT callback belongs to the driver instance of the listener's owner; `G2GlassesText` answers true for its own driver's two callbacks only, and only until it is released. `Listener.admits(address)` (default: false, every device refused) says whether the device at that address may be connected; `G2GlassesText` admits the pinned pair (before a pin, the bonded pair of the current connect); the listener never sees the device object, so it cannot judge by an advertised name or serial. Also the mic seam (T1.443, no hunk in `G2.kt`: the driver calls the shim `DeviceManager.handleGlassesMicData` with each LC3 packet after its own trailer cut and the per-arm duplicate check of hunk H10, `DriverHooks.micFresh`, which first hands each packet's arm and trailer counter to `MicSink.raw`): `DriverHooks.mic` (a `fun interface MicSink` taking the raw packet; null = dropped) and `DriverHooks.micPacket`, which `DeviceManager` calls; a sink that throws anything but a `VirtualMachineError` loses that packet only |
| `src/main/kotlin/app/hudcompanion/g2driver/GattConnect.kt` | the `connectGatt` helper: the API 37 `BluetoothGattConnectionSettings` overload (NEW) or the deprecated one (LEGACY, the upstream call), chosen by `DriverHooks.connectMode`; both pass `DriverHooks.autoConnect` (spec B-34: false = a direct connect, the upstream value; true = a background connect, one fixed log line before the overload) and LEGACY the LE transport. Runs inside the driver's scan callback, so a failure never leaves it as an exception (only a `VirtualMachineError` does): a `connect stop` log line (exception type only) and `null`, a `SecurityException` also calls `permissionMissing`, every stop calls `connectStopped` (the app stops the scan on the first stop; a listener that throws in either is logged by type and skipped). Before every open: refused (one fixed log line, no overload tried, not a stop) when no listener is installed, `linkClosed` is up or the listener does not own the callback (`Listener.owns`; a listener that throws does not own it); after that, refused the same way with its own fixed line when the listener does not admit the device (`Listener.admits`, asked with the device's address only: the address seam `addressOf`, default `{ it.address }`, is the one read and is assigned only by this module's tests, whose android.jar throws from `getAddress`; a listener or an address read that throws admits nothing) |
| `src/main/kotlin/app/hudcompanion/g2driver/LinkHooks.kt` | T1.450 link-timing seam: the dedicated `G2-link-timers` thread the two heartbeat timers post on (the frame is still built on the main looper), the periods (page heartbeat 4 s only while our page is up, or with no page while the app's Even AI window is open: `aiWindow`, `windowBeat`, hunk H11; keep-alive 60 s left then right 2 s later), the skipped-heartbeat log line, and the typed link events (`keepAliveSent`, `keepAliveEcho`, `linkAuthenticated`, `authRefused`, `armDropped`) forwarded to `DriverHooks.listener`, and (CASE-STATE) every inbound `0x81` payload, raw, to the case sink `DriverHooks.case` (a `fun interface CaseSink` taking the raw payload; null = dropped; the app's lives in its gate package) before the probe and the driver's own `0x81` handler; a listener or a case sink that throws loses the event (only a `VirtualMachineError` goes on); LINK-STABLE: a keep-alive post (the 60 s period) goes to the app's `wake` timer when one is set (a timer that also fires while the phone's CPU sleeps; a repost replaces the pending one, `cancel` ends it), every other post stays on the thread; `pageHeld` (written by the app's screen latch: released = every page frame held on the phone) makes `pageBeat` false even while the driver's `pageCreated` is true (its dashboard-close recovery sets it although the gate held the create). No hunk changed |
| `src/main/kotlin/app/hudcompanion/g2driver/WidgetHooks.kt` | T1.457 dashboard-widget seam (spec widget-v1): `attach` (called by hunk W1 once per driver instance) keeps one `Seam` per driver in a weak map: its `buildPackets` + `sendToGlasses` to ONE arm (right, or left for a reply to the left arm), its magic counter and its hub heartbeat message; `seam(driver)` reads it. `inbound` (called by hunk W2) hands every inbound `0x01` / `0x0C` payload with its arm to `WidgetHooks.sink` and every inbound `0x1F` payload (the dashboard layout service, row WIDGET-LAYOUT-PROBE) to `WidgetHooks.layout` only (null = dropped; a sink that throws loses that frame only, a `VirtualMachineError` goes on) |
| `src/main/kotlin/app/hudcompanion/g2driver/DeviceStore.kt` | `DeviceStore` (in-memory map) and `DeviceManager` (microphone audio: `handleGlassesMicData` forwards each packet to `DriverHooks.micPacket` and keeps nothing; T1.443) |
| `src/main/kotlin/app/hudcompanion/g2driver/DriverTypes.kt` | `PhotoRequest`, `NativeNotificationConfig` (defaults that turn nothing on: off, auto display off, DND on, 5 s; upstream defaults to auto display on and DND off), `NativeNotificationStatus`; and `DeviceSettings` (T1.462, ours: the display settings of a read reply or a silent push, raw values, null = not in that message; HEADUP-DRV: also `headUp` and `headUpAngle`, read tags 7 and 8, absent = off / 0 only in a reply with tag 1 = 1, else unknown) |
| `src/main/kotlin/app/hudcompanion/g2driver/utils/DeviceTypes.kt` | `DeviceTypes` |
| `src/main/kotlin/app/hudcompanion/g2driver/sgcs/SGCManager.kt` | the `SGCManager` base class (every member open, empty body) and `SceneFrame`/`SceneElement` |
| `src/main/kotlin/app/hudcompanion/g2driver/sgcs/FileShims.kt` | `NotificationIds` (our body, not upstream's `NotificationIds.kt`): the `msg_id` of a notification key, the same per key in a process-wide map in memory, a new one for a new or empty key; ids reserved in blocks of 100 in `DriverHooks.msgIdStore`, the block end written before its first id is issued, so no id repeats across driver instances, restarts and crashes; an empty store starts at the seconds since 2026-01-01 UTC; range 1..2^30-1; no store, a negative value or a full range: no id (the item fails); `forget(key)` / `forgetAll()` drop entries of the map (a removed notification, a cleared queue), so a new post of that key gets a new id |
| `src/main/kotlin/app/hudcompanion/g2driver/sgcs/NotificationText.kt` | ours, called by the hunks of `EvenNotificationProtocol.kt`: each string field of the notification JSON cleaned (C0/C1 controls and DEL to a space, a line feed kept; bidi overrides, isolates and marks U+202A-U+202E, U+2066-U+2069, U+200E, U+200F, U+061C dropped) and cut to its firmware byte cap (title, subtitle, app id 63, message 511, display name 31) between code points, with `…` inside the cap; the cut is `splitUtf8` of `:protocol` |

Shim signatures with more than four parameters mirror the vendored `G2.kt` call or override. ENGINEERING.md section 2
allows that per declaration, naming the mirrored call: each such shim carries `@Suppress("LongParameterList")` with
its reason on the same line (`SGCManager.<name>`, the `SceneElement`/`SceneFrame` constructors,
`NotificationJson.androidNotification` was one until the upstream file replaced that shim), never for a whole file, so a
new shim member with a long parameter list of our own fails detekt. File-wide suppressions on the shim files cover only
the mirror-only rules (`TooManyFunctions`, `EmptyFunctionBlock`, `UnusedParameter` and the like). The Kotlin gates
analyse shims; they skip only the copied files.

The frame gate and the connect veto: every frame the driver writes comes from `G2SendManager.buildPackets`, whose first
statement (hunk H1) asks `DriverHooks.frameGate`; with no gate installed nothing is written. `FrameGuard` of
`android/glasses` (one table, no profile) is the gate built for it; `G2GlassesText` of `android/glasses` installs it and
raises the veto before it builds a driver. `:glasses` depends on this module in main code; `:app` depends on
`:glasses` (`implementation`, so the driver types stay invisible to `:app`).
`GlassesSourceStructureTest` follows the bytes in the vendored source: `writeCharacteristic` is called in three places
only (`writeTo`, the file path, the notification path); the value written is `packet` in all three, an element of a
`sendManager.buildPackets` list (`writeTo` is called twice, from `writeOnePacket`; `writeOnePacket` twice, from
`sendToGlasses`; each of the 12 `sendToGlasses` calls (the twelfth is the widget seam of hunk W1) passes a `buildPackets` result; the file and notification paths
loop over their own); the one `writeDescriptor` writes the constant that switches notifications on at connect time (a
subscription, not a frame); no `connectGatt` call remains outside `GattConnect` and `GattConnect.connect` has exactly
four call sites. A new call of one of these helpers, or a new assignment of a characteristic value, fails that test, as
do a function reference, a backtick-quoted name or a reflective call of a write helper, a `packets` binding or
`sendToGlasses` argument that is more than the `buildPackets` call, and a write into a packet array. The bodies of
`writeTo`, `writeOnePacket` and `sendToGlasses` are pinned, comment-free and whitespace-normalised
(`WriteHelperBodies` in the tests): any statement added there fails. Outside them, in each member that calls
`sendManager.buildPackets` (the 12 `sendToGlasses` callers, the file loop, the notification loop; rules in
`PacketUses`, their planted breaks in `PacketUseRulesTest`): `packets`, `packet` and `targetChar` may only be bound,
looped over, passed to `sendToGlasses` and written, so a `fill`, `set`, `copyInto(destination = packet)`, alias or
`forEach` there fails; the write characteristics (`rightWriteChar`, `leftWriteChar`, `rightFileWriteChar`,
`leftFileWriteChar`) occur only in the `val targetChar = <name> ?:` binding or a `<name> != null` test, and `.value`
only as `targetChar.value = packet` (with no continuation line) or as a `ServiceID.<NAME>.value` constant, so a change
through the characteristic's own field (`rightWriteChar?.value?.fill(8)`) fails too. No main source of the module
(`G2.kt` and every other file under `src/main/kotlin`) may declare a `fun`, `val` or `var` extension whose name, the
identifier after the last `.` of the receiver with backticks stripped, is a word of a pinned body, whatever the
receiver looks like (lower case, a typealias, in parentheses, generic, package-qualified); none may have a
`typealias`, an `import ... as` or a backtick-quoted identifier, so `packets.indices` in `sendToGlasses` resolves to
the standard library. Not covered: a change in a member that does not call `sendManager.buildPackets`, and the
transport's own builder (`EvenBLETransport.buildPackets`). Being lexical, it
is backed by the driver run of `android/glasses` (`G2DriverFakeGattTest`): with an allow-all gate, every value written
to the fake characteristic is byte-equal to a packet the transport built for a frame the gate saw.

Log seam: `Bridge.log` forwards the driver's own log text unchanged, and the vendored `G2.kt` logs full payload hex
(`res:` lines), the advertisement hex with the serial and the serial itself (`Set device_name to`). A `DriverHooks`
listener must therefore mask before it stores or shows a line. `G2GlassesText` of `android/glasses` does: every line
goes through its masking sink (`text/log`) to the app's log port, together with the frame gate's decision line.

## Lint baseline

`make test-android` runs Android lint with `abortOnError` on (the default). `lint-baseline.xml` in the module holds the
`MissingPermission` findings of the vendored `sgcs/G2.kt` (GATT calls; the application requests the permission) and
nothing else: no entry for a shim file, so a new finding in a shim fails the build. `VendoredScopeTest` fails when the
baseline names a file other than the upstream-derived ones.

Regenerate after a re-sync (generated, never by hand), on a machine with the Android SDK: `./gradlew
:third_party:g2-driver:updateLintBaseline`, then check that the file list in
the baseline is still only the upstream-derived files. A finding that is new in a re-synced file belongs in the
baseline; a finding in a shim is fixed or suppressed in the shim with a reason.
