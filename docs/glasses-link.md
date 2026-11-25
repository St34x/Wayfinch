<!-- SPDX-License-Identifier: Apache-2.0 -->
# Glasses link: log port detail

Part of the [glasses module](../android/glasses/README.md) (`android/glasses/`), kept in its own file for the
40-line README limit. The README keeps the rule; this file keeps the detail.

**Log port values kept whole.** Every line passes `LogMask` (addresses, serials, hex runs) before `GlassesLog` sees it,
and a driver line with a detail after its label is cut after the label. Three value lines are the exception and are
kept whole:

- `G2: Charging: <bool>`
- the per-arm `G2: Authentication response: <L|R> secAuth=<true|false|?>`
- `G2: Scan failed with error code: <int>`

**Which arm.** Which arm sent WAKE_UP and the per-arm audio are the `nativeai: in arm=..` and `audio: arm=..` lines
(`gate/NativeAiFrameLine`, `gate/MicArmLog`; counts and ids only).
