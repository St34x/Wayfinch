<!-- SPDX-License-Identifier: Apache-2.0 -->
# Building the Android app

How to build the release APK from source, sign it with your own key and install it. The commands below are what the
build does today; nothing here needs a value from this repository's maintainers.

## Requirements

- A JDK 21 (`JAVA_HOME`, or `java` on `PATH`). Gradle does not download one (`android/gradle.properties`).
- The Android SDK with platform 37 and build tools 37.0.0, `ANDROID_HOME` set to it.
- Network access for the first build: the pinned Gradle wrapper and every dependency are downloaded and checked
  against their recorded checksums (`android/gradle/wrapper/gradle-wrapper.properties`,
  `android/gradle/verification-metadata.xml`); a changed file stops the build.

## One command

```sh
make android-apk                          # the example applicationId of android/gradle.properties
make android-apk APP_ID=org.example.hud   # your own applicationId (Gradle property appId)
```

It runs `./gradlew :app:assembleRelease :app:checkReleaseApk` in `android/`. `checkReleaseApk` reads the APK back with
`aapt2`: not debuggable, minSdk 37, none of the debug-only screens. The output is in
`android/app/build/outputs/apk/release/`:

- `app-release.apk` when all four signing values below are set (signed with your key);
- `app-release-unsigned.apk` when none is set. The build then ends with a warning that starts
  `release signing: none of` and says the APK is UNSIGNED. An unsigned APK does not install; sign it (below) first.

Some but not all four values set is an error: the build stops at configuration and names the missing ones (never a
value). The release build never falls back to the Android debug key.

The release and prototype APKs carry native libraries (ONNX Runtime, the voice gate) for arm64-v8a only, the ABI of the
phone. `-PapkAbis=all` (or a comma list of `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`) changes that; any other value
stops the build. The debug build always keeps every ABI, so the emulator (x86_64) runs it.

## Your own signing key

Make a key once, outside the repository, and keep a backup: an installed app only takes updates signed with the same
key, so a lost key means uninstalling the app (and its data) to install a new build.

```sh
keytool -genkeypair -keystore ~/keys/hud-release.jks -alias release -keyalg RSA -keysize 4096 -validity 10000
```

`keytool` asks for the passwords; do not pass them on the command line (`-storepass` lands in the shell history and
the process list).

## Giving the build the key

Four names, all or none: `RELEASE_STORE_FILE` (the key file, an absolute path; a relative one is read from
`android/app/`), `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`. Each one is read as a Gradle
property first, then as an environment variable of the same name. Two ways:

- In your own `~/.gradle/gradle.properties` (outside the repository; `chmod 600` it), one `NAME=value` line each.
- As environment variables of the shell that runs `make android-apk`, for example from your password manager's CLI.

Never put them in `android/gradle.properties`: that file is tracked, and the build refuses to start when it sets any
of the four names; the repository's hygiene check (`make test`) also fails on any tracked file that sets one of them
to a value. Do not pass the passwords as `-P` options either (command line, shell history). The build itself prints no
value: its messages give only the names, and the values reach the signing config in a holder that prints as
`release signing values (not shown)`. Gradle's own `properties` task (`./gradlew :app:properties`) does print every
Gradle property, so values from `~/.gradle/gradle.properties`, `-P` or `ORG_GRADLE_PROJECT_<name>` show there in
clear; values from plain environment variables do not, which makes them the better place for the passwords. The values
are read when Gradle configures the build, for every task (a partial set stops `test` too), and stay in memory. The
repository's `.gitignore` ignores `*.jks`, `*.keystore`, `*.p12`, `*.pfx` and `*.key` files; keep the key outside the
repository anyway.

To sign an APK that was built unsigned instead, use the build tools' `apksigner` (it asks for the password):

```sh
apksigner sign --ks ~/keys/hud-release.jks --out app-release.apk app-release-unsigned.apk
apksigner verify --print-certs app-release.apk
```

## Installing

- With a cable: enable USB debugging on the phone, then `adb install app-release.apk` (`adb install -r` over an
  installed copy).
- Without a cable: copy or download the APK to the phone and open it; Android asks once to allow installs from that
  app.

An update installs over the app only with the same applicationId and the same key. Release builds carry version
code 1 and version name 0.1 today; a version code that rises with each release is planned.

The `prototype` build type is a separate APK that Gradle never signs ([android/README.md](../android/README.md)).
