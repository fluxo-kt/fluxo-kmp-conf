# Isolated Projects in fluxo-kmp-conf

fluxo works with Gradle's Isolated Projects when the build applies fluxo's settings plugin. Nothing else changes for a consumer: one code path serves builds with and without the feature, so never branch behaviour on whether it is on (a clearer error message is the one exception). The compat case `isolated-projects` guards this; run it after any change to how projects are set up.

## The rule every change follows

Code running for a project reads and changes only that project. Anything modules share goes through `FluxoBuild`, one object per build held by a build service.

| You need | Do this | Not this |
|---|---|---|
| a fact about the root (its folder, name, flags) | read it once in `FluxoBuild`, or `isolated.rootProject` | `rootProject.…` from a module |
| the parent module's settings | `FluxoConfigurationExtensionImpl.parent`, which looks up `FluxoBuild.configurations` by path | `project.parent.extensions` |
| something done in every module | do it in `FluxoKmpConfPlugin.apply`, which runs for each project | `allprojects`, `subprojects`, `gradle.beforeProject` |
| a root task over all modules' reports | the module's own task copies its report under its `build/`, records plain data (path, folder) in `FluxoBuild`, and the root task reads those records lazily | a module configuring a root task |
| a module task that must be followed by a root task | name it by path: `finalizedBy(":mergedTestReport")` | `rootProject.tasks.named(…)` |

Keep live `Project` and task objects out of `FluxoBuild`. The finished `fluxoConfiguration` of each project is the one exception, because children inherit from it.

## Why it is built this way

- **Inheritance needs no settings-level DSL.** Gradle finishes a parent project, its `afterEvaluate` included, before it starts a child, also when unrelated projects are configured in parallel. So a module can read its parent's finished settings, and the root's `fluxoConfiguration {}` stays the place for shared defaults.
- **The settings plugin applies the main plugin to each module**, in `gradle.lifecycle.beforeProject`. Only settings can reach every project without one project touching another. Without the settings line the root still applies the plugin through `subprojects`, which Isolated Projects refuse.
- **Reports are recorded, not resolved through configurations.** Outgoing variants would add a configuration and a dependency per module and report kind for files that never leave the build.

## Limits, none of them fluxo's code

| Case | What happens | What to do |
|---|---|---|
| no fluxo settings line, several modules | fluxo fails and names the line to add | add it |
| a flag set only in a parent module's `gradle.properties` | its children no longer see it | set it in the root `gradle.properties` |
| Kotlin/JS or Wasm in a build with several modules | fails on Kotlin 2.5.0 | Kotlin 2.5.20-Beta1 or newer, the `org.jetbrains.kotlin.ecosystem` settings plugin and `kotlin.npmIsolatedProjectsSupport=Preview` ([KT-80311](https://youtrack.jetbrains.com/issue/KT-80311)) |
| Gradle Doctor (`enableGradleDoctor`, off by default) | the plugin reaches into other projects | leave it off |
| the atomicfu Gradle plugin (`org.jetbrains.kotlinx.atomicfu`, seen on 0.33.0) | it reads the root project from every module ([atomicfu #459](https://github.com/Kotlin/kotlinx-atomicfu/issues/459)) | use the plugin Kotlin ships instead, see below |
| `allprojects {}` or `subprojects {}` in the root script, or `rootProject.file(…)` in a module | the script itself reaches into other projects | move the block into each module; `rootDir` or `isolated.rootProject.projectDirectory` for paths |
| the `taskTree` task | the same, in its plugin | Gradle's own `--task-graph` |

## Atomicfu: use the plugin Kotlin ships

Kotlin publishes its own atomicfu plugin with every version, and it touches only its own project. On the JVM it gives the same classes as the external one: two libraries built both ways had equal class counts, rewritten atomics and passing tests under Isolated Projects. It adds no dependencies, so the module declares them:

```kotlin
plugins { id("org.jetbrains.kotlin.plugin.atomicfu") version "<your Kotlin version>" }

atomicfuCompilerPlugin {
    isJvmIrTransformationEnabled = true
    isJsIrTransformationEnabled = true
    isNativeIrTransformationEnabled = true
}

kotlin.sourceSets {
    commonMain.dependencies { compileOnly("org.jetbrains.kotlinx:atomicfu:<version>") }
    commonTest.dependencies { implementation("org.jetbrains.kotlinx:atomicfu:<version>") }
}
```

Only the JVM was built this way. The external plugin also adds, by its source, `atomicfu` as a real dependency for Native and Wasm, and `org.jetbrains.kotlin:kotlinx-atomicfu-runtime` for JS; declare those yourself and compare the published dependencies before switching a library that has such targets. The standard library's own atomics (`kotlin.concurrent.atomics`) need no plugin, but are still marked `@ExperimentalAtomicApi` in Kotlin 2.5.0.

## Checking a change

Always pass `-Dorg.gradle.isolated-projects.diagnostics=true`. Without it, a violation inside a caught exception (`runCatching`, a compat wrapper) leaves the build green. The compat case plants such a violation and expects the build to fail, which proves the check can see one.
