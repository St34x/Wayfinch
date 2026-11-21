// SPDX-License-Identifier: Apache-2.0
// Applied by app/build.gradle.kts (T1.59): reads the release signing values, all four or none, and tests that reader
// (`checkReleaseSigning`, part of `check`). A script plugin sees neither the Android Gradle plugin nor the caller's
// functions, so it only sets `extra["releaseSigning"]`: a holder of the four values in `releaseSigningNames` order, or
// of null (an unsigned release APK; the caller then sets no signing config, so release never falls back to a debug
// key). The holder's toString shows no value: Gradle's `properties` task prints every extra property with toString.
// Each value is a Gradle property (~/.gradle/gradle.properties, ORG_GRADLE_PROJECT_<name>), else the environment
// variable of the same name. android/gradle.properties is tracked: a name set there is refused. No value is printed.
// ReleaseSigningTest pins this whole file (SHA-256): an edit here needs the new hash there.
import java.util.Properties
import java.util.UUID
import java.util.function.Supplier

val releaseSigningNames =
    listOf("RELEASE_STORE_FILE", "RELEASE_STORE_PASSWORD", "RELEASE_KEY_ALIAS", "RELEASE_KEY_PASSWORD")
val releaseSigningShown = "release signing values (not shown)"

/** The four values from [lookup] (blank counts as unset), or null when none is set; fails naming the missing ones. */
fun releaseSigningValues(lookup: (String) -> String?): List<String>? {
    val values = releaseSigningNames.map { name -> lookup(name)?.takeIf { it.isNotBlank() } }
    val missing = releaseSigningNames.filterIndexed { i, _ -> values[i] == null }
    if (missing.size == releaseSigningNames.size) return null
    if (missing.isNotEmpty()) {
        throw GradleException("release signing: set all of $releaseSigningNames or none; missing: $missing")
    }
    return values.filterNotNull()
}

/** A lookup that takes the [property] when it is set and not blank, else the [environment] value. */
fun firstSet(
    property: (String) -> String?,
    environment: (String) -> String?,
): (String) -> String? = { name -> property(name)?.takeIf { it.isNotBlank() } ?: environment(name) }

/** The signing names that a [tracked] properties file sets, with any value (a value there would be committed). */
fun trackedSigningNames(tracked: Properties): List<String> = releaseSigningNames.filter { tracked.containsKey(it) }

/** [values] for the app script, behind a toString that shows none of them. */
fun releaseSigningHolder(values: List<String>?): Supplier<List<String>?> =
    object : Supplier<List<String>?> {
        override fun get(): List<String>? = values

        override fun toString(): String = releaseSigningShown
    }

val trackedNames =
    trackedSigningNames(Properties().apply { rootDir.resolve("gradle.properties").reader().use { load(it) } })
if (trackedNames.isNotEmpty()) {
    throw GradleException(
        "release signing: android/gradle.properties (tracked) sets $trackedNames; " +
            "set them in ~/.gradle/gradle.properties or the environment (docs/building-android.md)",
    )
}
val gradleProperty: (String) -> String? = { providers.gradleProperty(it).orNull }
val releaseSigning = releaseSigningValues(firstSet(gradleProperty, { providers.environmentVariable(it).orNull }))
extra["releaseSigning"] = releaseSigningHolder(releaseSigning)

val unsignedMessage =
    "release signing: none of $releaseSigningNames is set, so the release APK is UNSIGNED " +
        "(app-release-unsigned.apk): sign it yourself, or set all four (docs/building-android.md)"
tasks.matching { it.name == "assembleRelease" }.configureEach {
    val unsigned = releaseSigning == null
    doLast { if (unsigned) logger.warn(unsignedMessage) }
}

// The reader on a table of throwaway values made when the task runs (random texts, a store path under this task's own
// temporary dir, where no file is made); no value is written to a file or printed. Then the extra properties of this
// project and its parents (what `properties` prints): a RELEASE_ name only as Gradle's own entry of that Gradle
// property, and no other entry holding a signing value.
tasks.register("checkReleaseSigning") {
    group = "verification"
    description = "Table test of the release signing reader on throwaway values (T1.59)"
    val extraProperties = generateSequence(project) { it.parent }.map { it.extensions.extraProperties }.toList()
    doLast {
        val first = releaseSigningNames.first()
        val dummy =
            releaseSigningNames.associateWith { UUID.randomUUID().toString() } +
                (first to temporaryDir.resolve("throwaway-${UUID.randomUUID()}.jks").path)
        val all = releaseSigningNames.map { dummy.getValue(it) }
        check(releaseSigningValues { null } == null) { "nothing set did not give an unsigned build" }
        check(releaseSigningValues { " " } == null) { "blank values did not count as unset" }
        check(releaseSigningValues(dummy::get) == all) { "all four set did not give the four values in order" }
        releaseSigningNames.forEach { left ->
            val error = runCatching { releaseSigningValues { (dummy - left)[it] } }.exceptionOrNull()
            val message = error?.message.orEmpty()
            check(error is GradleException && message.endsWith("missing: [$left]")) { "$left unset: no clear error" }
            check(all.none { it in message }) { "the error for $left unset holds a value" }
        }
        val (store, alias) = releaseSigningNames[1] to releaseSigningNames[2]
        val property = mapOf(store to "p", alias to " ")
        val environment = mapOf(store to "e", alias to "e")
        val lookup = firstSet(property::get, environment::get)
        check(lookup(store) == "p" && lookup(alias) == "e" && lookup(first) == null) { "firstSet: wrong source" }
        val tracked = Properties().apply { setProperty(releaseSigningNames.last(), "") }
        check(trackedSigningNames(tracked) == listOf(releaseSigningNames.last())) { "a tracked empty name passes" }
        check(trackedSigningNames(Properties().apply { setProperty("appId", "a.b") }).isEmpty()) { "appId refused" }
        val holder = releaseSigningHolder(all)
        check(holder.get() == all && all.none { it in "$holder" }) { "the holder shows a value" }
        check("${extraProperties.first()["releaseSigning"]}" == releaseSigningShown) { "releaseSigning: no holder" }
        val live: List<Any?> = releaseSigning.orEmpty()
        extraProperties.flatMap { it.properties.entries }.forEach { (name, value) ->
            val held = (value as? Iterable<*>)?.toList() ?: listOf(value)
            val named = name.startsWith("RELEASE_")
            check(if (named) value == gradleProperty(name) else held.none { it in live }) {
                "the extra property $name holds a release signing value"
            }
        }
    }
}
tasks.named("check") { dependsOn("checkReleaseSigning") }
