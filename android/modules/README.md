<!-- SPDX-License-Identifier: Apache-2.0 -->
# android/modules

Feature modules of the app (core and modules). `settings.gradle.kts` includes every `modules/<id>/` that holds a
`build.gradle.kts` as `:modules:<id>`; a folder without one (this README alone) is ignored. A `-PjvmOnly=true` build
includes none of them. A module declares its own manifest of permissions, hosts and surfaces (planned, T1.155).
In a full build `:module-api` puts every `:modules:<id>` on the classpath of its `docs/modules.md` generator and tests,
and each must register its `Module` as a `ServiceLoader` service; `-PjvmOnly=true` does not judge that page (T1.427).
The only module so far is the to-do list ([README](todo/README.md)); the image Home dashboard module was removed
(T1.451: the vendor firmware dashboard is the only idle screen on the glasses).
