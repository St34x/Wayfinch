<!-- SPDX-License-Identifier: Apache-2.0 -->
# Third-party notices

**The source tree bundles four third-party items:** the vendored G2 driver source, the Silero VAD model with two files
ported from its Java example, one file ported from MentraOS (`PcmFrameAssembler`) and one text (the Contributor
Covenant), all listed below; the three binary dependencies listed with them (LC3 decoder, ONNX Runtime, Markwon core with
its commonmark-java parser) are fetched at
build time, not stored in the tree. Every
other file in this repository is Wayfinch's own work under the Apache License 2.0 ([`LICENSE`](LICENSE),
[`NOTICE`](NOTICE)).

## Vendored G2 driver (`android/third_party/g2-driver/`)

- Component: the driver layer for Even Realities G2 glasses (five Kotlin files) of the MentraOS project.
- Source: <https://github.com/Mentra-Community/MentraOS>, commit `51f16163a8ab363ede97f635fbad05bbd780c451`; paths,
  per-file hashes, package mapping and the modification log: [`UPSTREAM.md`](android/third_party/g2-driver/UPSTREAM.md).
- Copyright: 2026 Mentra Labs, Inc. (as stated in the upstream LICENSE).
- Licence: Apache License 2.0; the upstream licence text is kept unchanged as
  [`LICENSE`](android/third_party/g2-driver/LICENSE) next to the code. The upstream module has no NOTICE file and the
  copied files carry no copyright header of their own.
- Changes: each copied file starts with an SPDX line and a "Copied from ...; modified by The Wayfinch Authors" line, and
  its `package`/`import` prefix is rewritten into this project's namespace; later modifications are listed in
  `UPSTREAM.md`. The files compile into the library `:third_party:g2-driver`, which `:glasses` depends on in main code;
  the app module `:app` depends on `:glasses`, so this code ships in the app. Host shims of ours (listed in
  `UPSTREAM.md`) stand in for the upstream classes that are not copied.

## LC3 decoder (`com.mentraglass:lc3Lib:3.3.0-dev.595`, binary dependency)

- Component: the prebuilt LC3 codec library of the MentraOS project (AAR from Maven Central, pinned by SHA-256 in
  `android/gradle/verification-metadata.xml`), used by `:audio` to decode the glasses microphone (T1.453).
- Licence: Apache License 2.0 (its POM). It bundles Google liblc3 (Copyright 2022 Google LLC, Apache-2.0) and
  rnnoise (BSD-3-Clause) inside `liblc3.so`; the same JNI sources are at
  `mobile/modules/bluetooth-sdk/android/lc3Lib/` of MentraOS commit `51f16163a8ab363ede97f635fbad05bbd780c451`.
- Not in the source tree: Gradle resolves the pinned artifact; it ships inside the app APK.

## ONNX Runtime (`com.microsoft.onnxruntime:onnxruntime-android:1.22.0`, binary dependency)

- Component: Microsoft ONNX Runtime for Android (AAR from Maven Central, pinned by SHA-256 in
  `android/gradle/verification-metadata.xml`), used by `:audio` to run the Silero VAD model of the speech gate.
- Licence: MIT (its POM), Copyright (c) Microsoft Corporation.
- Not in the source tree: Gradle resolves the pinned artifact; it ships inside the app APK.

## Silero VAD (model `android/audio/src/main/assets/silero_vad.onnx` and two ported files)

- Component: the Silero VAD model `src/silero_vad/data/silero_vad.onnx` (2,327,524 B, SHA-256
  `1a153a22f4509e292a94e67d6f9b85e8deb25b4988682b7e174c65279d8788e3`), copied unchanged, and the official Java example
  (`examples/java-example`, `SlieroVadOnnxModel.java`, `SlieroVadDetector.java`) ported to Kotlin in
  `android/audio/src/main/kotlin/app/hudcompanion/audio/vad/SileroOnnx.kt` and `VadDetector.kt`.
- Source: <https://github.com/snakers4/silero-vad>.
- Licence: MIT, Copyright (c) 2020-present Silero Team.
- Licence text (the Silero repository `LICENSE`, verbatim):

```text
MIT License

Copyright (c) 2020-present Silero Team

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## PCM frame assembler (MentraOS, ported file)

- Component: `PcmFrameAssembler` of
  `mobile/modules/bluetooth-sdk/android/src/main/java/com/mentra/bluetoothsdk/stt/SpeechActivityEngine.kt`, ported to
  `android/audio/src/main/kotlin/app/hudcompanion/audio/vad/PcmFrameAssembler.kt` (our package, explicit API, no
  silence feed).
- Source: <https://github.com/Mentra-Community/MentraOS>.
- Licence: Apache License 2.0, Copyright 2026 Mentra Labs, Inc. (as stated in the upstream LICENSE).

## Markwon (`io.noties.markwon:core:4.6.2`, binary dependency)

- Component: the Markwon Markdown library, core module (AAR from Maven Central, pinned by SHA-256 in
  `android/gradle/verification-metadata.xml`), used by `:app` to render chat messages in the Assistant tab (bold,
  italics, lists, code, links). Only the core module ships: no image, HTML or linkify module.
- Licence: Apache License 2.0 (its POM). The AAR carries no NOTICE file. It depends on commonmark-java 0.13.0
  (`com.atlassian.commonmark:commonmark`, BSD 2-Clause: the project's published licence; the resolved POMs state none
  and the jar carries no licence file, so this is not verified against the artifact).
- Not in the source tree: Gradle resolves the pinned artifacts; they ship inside the app APK.

## Contributor Covenant (`CODE_OF_CONDUCT.md`)

- Component: Contributor Covenant Code of Conduct, version 2.1, created by Coraline Ada Ehmke.
- Source: <https://www.contributor-covenant.org/version/2/1/code_of_conduct/> (text as published there). The page
  as published in 2022 states that the Contributor Covenant is released under the CC BY 4.0 licence (archived copy:
  <https://web.archive.org/web/20221214154300/https://www.contributor-covenant.org/version/2/1/code_of_conduct/>).
- Licence: Creative Commons Attribution 4.0 International (`CC-BY-4.0`),
  <https://creativecommons.org/licenses/by/4.0/>. It is not under the project's Apache-2.0 licence.
- Changes: the `[INSERT CONTACT METHOD]` placeholder is replaced by this project's reporting channel, and a
  comment with the SPDX id, the licence link and this change note is added at the top. The rest of the text,
  including its Attribution section, is unchanged.

## Dependencies

Dependencies are not bundled. They are installed separately and keep their own licences:

- **Runtime** (the Hermes plugin): only libraries of the Hermes venv; the plugin installs nothing. A base Hermes
  install provides `cryptography`; `aiohttp` comes with Hermes' messaging extras, `jsonschema` with its `mcp` extra
  and `PyYAML` (operator CLI only) only through extras that pull it in, so a Hermes installed without them lacks
  those libraries.
- **Development** (tests and quality gates): pinned with SHA-256 hashes in `requirements-dev.txt`; the pinned
  gitleaks binary is downloaded and checksum-verified by `tools/secret-scan.sh`. The SAST and dependency scanners
  (opengrep, OSV-Scanner) are downloaded by `make security-fetch` and checksum-verified before every run; they are not
  redistributed and not bundled (details and licences: [`docs/dependencies.md`](docs/dependencies.md)).

Each direct dependency, with its version and SPDX licence identifier, is listed in
[`docs/dependencies.md`](docs/dependencies.md).

## How notices will be recorded

- **Vendored or ported source** (the open-source G2 driver layer under `android/third_party/g2-driver/`): the
  upstream licence and notice files stay unchanged next to the code; an `UPSTREAM.md` there records the upstream URL,
  the pinned commit, the licence and our changes; ported files keep the upstream copyright lines and an SPDX
  expression naming both licences (for example `Apache-2.0 AND MIT`); and this file gets a section with the
  component, version, licence, copyright notice and source URL.
- **Binary releases** (the Android app): this file will be generated from the build's licence inventory, checked
  against a licence allowlist, shipped with each release and shown in the app.
- A change that adds third-party code updates this file in the same commit.
