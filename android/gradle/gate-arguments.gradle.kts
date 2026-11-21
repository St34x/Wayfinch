// SPDX-License-Identifier: Apache-2.0
// Applied by the root build.gradle.kts (split out for its 400-line limit, T1.425): the argument handling of the
// detekt and ktlint gates. One OS argument holds 128 KiB at most (Linux MAX_ARG_STRLEN) and the source paths of every
// module are one list that grows with the repository, so detekt reads that list from an argument file (`@file`, one
// argument per line, expanded inside the process by detekt's JCommander) and every JavaExec task checks its final
// arguments. A script plugin cannot share functions: the root build reads `inputArguments` through `extra`.
val maxArgument = 120_000

val requireArgumentsFit: (List<String>) -> Unit = { args ->
    val sizes = args.map { it.toByteArray().size }
    check(sizes.none { it > maxArgument }) {
        "a gate argument is ${sizes.max()} bytes, over $maxArgument (the OS limit of one argument is 131072): " +
            "pass a long list as an @argument file (build/gates/*.args)"
    }
}

val inputArguments: (String, Collection<File>) -> List<String> = { name, files ->
    val list = File(projectDir, "build/gates/$name.args")
    list.parentFile.mkdirs()
    list.writeText("--input\n" + files.joinToString(",") + "\n")
    listOf("@$list")
}
extra["inputArguments"] = inputArguments

// Applied before the gates are registered, so this doFirst is added first and runs last: after the task's own
// doFirst that sets `args`.
tasks.withType<JavaExec>().configureEach {
    doFirst { requireArgumentsFit(args.orEmpty()) }
}

// The guard on a list of 4000 paths (far over the cap inline): the inline form is refused, the argument file passes
// and holds every path. Run by `check`; the real gates call the same two functions.
val gateArguments by tasks.registering {
    group = "verification"
    description = "The argument guard of the detekt and ktlint gates (a list over 120 KB must not be one argument)"
    doLast {
        val paths = (1..4000).map { File("/p/" + "d".repeat(50) + "/F$it.kt") }
        val inline = listOf("--input", paths.joinToString(","))
        check(runCatching { requireArgumentsFit(inline) }.isFailure) { "an inline list over the cap was accepted" }
        val wired = inputArguments("guard-test", paths)
        requireArgumentsFit(wired)
        check(File(wired.single().drop(1)).readLines() == inline) { "the argument file lost paths" }
    }
}
tasks.named("check") { dependsOn(gateArguments) }
