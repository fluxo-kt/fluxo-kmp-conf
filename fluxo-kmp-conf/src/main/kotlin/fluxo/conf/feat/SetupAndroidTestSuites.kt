package fluxo.conf.feat

import org.gradle.api.Project
import org.gradle.api.tasks.testing.Test
import org.gradle.language.base.plugins.LifecycleBasePlugin.CHECK_TASK_NAME

/**
 * Runs AGP's custom host test suites (`android.testOptions.suites`, AGP 9.6+) from `check`.
 *
 * AGP registers each suite as a Gradle `Test` task named `test<Variant><Suite><Target>TestSuite`
 * but leaves it out of `test`, `check` and `connectedCheck` (developer.android.com/studio/preview/
 * test-suites, read 2026-11-28), so a suite's failures would never fail the gate. Matched by type
 * and name, no AGP API: the tasks need nothing else, and older AGP simply has none. Device suites
 * aren't `Test` tasks and stay out, as `androidTest` does. Suites of variants in
 * `noVerificationBuildTypes`/`noVerificationFlavors` stay out too, like their unit tests.
 *
 * Everything else fluxo gives `Test` tasks already applies (hang timeout, `failFast` off, the
 * merged report); the per-case time limit doesn't, as a suite is author-declared: the place for
 * slow cases.
 */
internal fun Project.runAndroidTestSuitesFromCheck(ignored: Collection<String>) {
    val suites = tasks.withType(Test::class.java).matching { t ->
        t.name.startsWith("test") && t.name.endsWith("TestSuite") &&
            ignored.none { t.name.contains(it, ignoreCase = true) }
    }
    tasks.named { it == CHECK_TASK_NAME }.configureEach { dependsOn(suites) }
}
