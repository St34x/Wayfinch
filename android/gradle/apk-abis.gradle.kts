// SPDX-License-Identifier: Apache-2.0
// Applied by app/build.gradle.kts (split out for its 400-line limit): -PapkAbis, the native ABIs of the release and
// prototype APKs (I-25, R16). `all` = no filter, else a comma list of known ABIs; default arm64-v8a, the phone's ABI.
// Gradle API only (a script plugin sees no Android Gradle plugin class): the caller reads `extra["apkAbis"]`, a comma
// list, empty for `all`.
val knownAbis = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
val requestedAbis =
    providers
        .gradleProperty("apkAbis")
        .orElse("arm64-v8a")
        .get()
        .trim()
        .split(",")
        .map(String::trim)
require(requestedAbis == listOf("all") || knownAbis.containsAll(requestedAbis)) {
    "apkAbis: 'all', or a comma list of $knownAbis; got '${requestedAbis.joinToString(",")}'"
}
extra["apkAbis"] = requestedAbis.filter { it != "all" }.joinToString(",")
