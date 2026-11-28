# AGENTS.md — `checks/intellij-platform/`

Loads with the root `AGENTS.md` when a file here is touched; holds this local-only check build's own surprises.

- **`checks/intellij-platform/` uses the IJ Platform settings plugin intentionally.** The IntelliJ Platform artifacts use repository layouts that plain Maven declarations do not model reliably (`idea:ideaIU` resolves through the plugin's repository helpers). Keep `org.jetbrains.intellij.platform.settings` in `settings.gradle.kts`, use `intellijPlatform { defaultRepositories() }`, and apply `id("org.jetbrains.intellij.platform")` without a version in `build.gradle.kts` so the project plugin comes from the settings plugin classpath. Re-adding a versioned alias in the project plugin block causes Gradle's "already on the classpath with an unknown version" failure. Running `check` may download IntelliJ IDEA; it is local-only and not wired to CI.
