# Isolated Projects in FluxoKMPConf

FluxoKMPConf works with Gradle's Isolated Projects when the build applies FluxoKMPConf's settings plugin. Nothing else changes for a consumer: one code path serves builds with and without the feature, so never branch behaviour on whether it is on (a clearer error message is the one exception). The compat case `isolated-projects` guards this; run it after any change to how projects are set up.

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

## Limits, none of them FluxoKMPConf's code

| Case | What happens | What to do |
|---|---|---|
| no FluxoKMPConf settings line, several modules | FluxoKMPConf fails and names the line to add | add it |
| a flag set only in a parent module's `gradle.properties` | its children no longer see it | set it in the root `gradle.properties` |
| Kotlin/JS or Wasm in a build with several modules | fails on Kotlin 2.5.0 | Kotlin 2.5.20-Beta1 or newer, the `org.jetbrains.kotlin.ecosystem` settings plugin and `kotlin.npmIsolatedProjectsSupport=Preview` ([KT-80311](https://youtrack.jetbrains.com/issue/KT-80311)) |
| Gradle Doctor (`enableGradleDoctor`, off by default) | the plugin reaches into other projects | leave it off |
| the atomicfu Gradle plugin (`org.jetbrains.kotlinx.atomicfu`, seen on 0.33.0) | it reads the root project from every module ([atomicfu #459](https://github.com/Kotlin/kotlinx-atomicfu/issues/459)) | remove it and set `setupKotlinXAtomicfu = true`, which uses the plugin Kotlin ships |
| `allprojects {}` or `subprojects {}` in the root script, or `rootProject.file(…)` in a module | the script itself reaches into other projects | move the block into each module; `rootDir` or `isolated.rootProject.projectDirectory` for paths |
| the `taskTree` task | the same, in its plugin | Gradle's own `--task-graph` |

## Checking a change

Always pass `-Dorg.gradle.isolated-projects.diagnostics=true`. Without it, a violation inside a caught exception (`runCatching`, a compat wrapper) leaves the build green. The compat case plants such a violation and expects the build to fail, which proves the check can see one.
