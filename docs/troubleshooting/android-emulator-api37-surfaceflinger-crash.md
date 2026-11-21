<!-- SPDX-License-Identifier: Apache-2.0 -->
# API 37 x86_64 emulator crash-loops headless

## Symptom
The API 37 `google_apis` x86_64 emulator boots (`sdk=37`) but the UI restarts every ~10 s; tombstone:
`Abort message: 'Assertion failed: !rcEnc->featureInfo()->hasReadColorBufferDma'` in `/system/bin/surfaceflinger`
(stack in `RegionSamplingThread`). `adb exec-out screencap -p` returns that assertion text (72 bytes, no PNG) and
restarts the UI too.

## Context
Headless emulator (`-no-window`) with software GL, emulator 37.2.12, images 37.0 r6 / 37.1 ps16k r9.

## Cause
A graphics-feature assertion in the image's surfaceflinger with the software renderer, hit by every read-back of a
colour buffer: the navigation handle's region sampling (gesture navigation) and `screencap`.

## Fix
No `-gpu` mode or `-feature -GLDMA` flag helped. What works (2026-11-01, image 37.0, `-gpu auto-no-window`):
1. Switch to three-button navigation once (it survives reboots without `-wipe-data`); repeat the command until it
   succeeds, the UI may restart once: `adb shell cmd overlay enable-exclusive --category
   com.android.internal.systemui.navbar.threebutton`. surfaceflinger then keeps its pid.
2. Take screenshots from the emulator, not from the device: `adb emu screenrecord screenshot <file.png>` (a PNG of
   the display, written on the emulator host; never `screencap`).
3. If the launcher shows "isn't responding" after the restarts: `adb shell pm disable-user --user 0
   com.google.android.apps.nexuslauncher`.
Give the AVD `hw.ramSize=2048` in its `config.ini`: with the `pixel_6` default qemu took 11 GB. The task snapshot
persister (`TaskSnapshotPer`) of system_server can still hit the assertion when an app goes to the background
(force-stop, relaunch): wait for `sys.boot_completed`, keep relaunches few, restart the emulator if it dies.
Otherwise run runtime checks on an **API 36** image (with a test-only minSdk override).

## Verified
Crash loop: headless emulator with the versions above, 2026-10-04. Three-button work-around, `emu screenrecord
screenshot` and the RAM setting: same emulator, image 37.0, 2026-11-01.

## Related
`android-emulator-egress-capture-empty.md`
