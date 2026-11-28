package fluxo.conf.feat

import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.testing.Test
import org.gradle.language.base.plugins.LifecycleBasePlugin.CHECK_TASK_NAME

/**
 * Runs AGP's custom host test suites (`android.testOptions.customSuites`, AGP 9.6+) from `check`.
 *
 * AGP registers each suite as a Gradle `Test` task named `test<Variant><Suite><Target>TestSuite`
 * but leaves it out of `test`, `check` and `connectedCheck` (developer.android.com/studio/preview/
 * test-suites, read 2026-11-28), so a suite's failures would never fail the gate.
 *
 * Device suites (connected or Gradle-managed devices) use the SAME task class
 * (`TestSuiteTestTask`, AGP 9.6.0-alpha07) and the same name pattern, so type and name alone
 * would make `check` demand a device. They are told apart by the task's own
 * `includeConnectedDevices`/`managedDevices` inputs, read reflectively at graph time: that class
 * is internal AGP, absent before 9.6, and fluxo compiles against an older AGP. Device suites stay
 * out, as `androidTest` does. Suites of variants in `noVerificationBuildTypes`/
 * `noVerificationFlavors` stay out too, like their unit tests.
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
    val hostSuites = provider { suites.filter { !it.runsOnDevices() } }
    tasks.named { it == CHECK_TASK_NAME }.configureEach { dependsOn(hostSuites) }
}

private fun Task.runsOnDevices(): Boolean {
    fun value(name: String) = (if (hasProperty(name)) property(name) else null)
        .let { (it as? Provider<*>)?.orNull ?: it }
    return value("includeConnectedDevices") == true ||
        (value("managedDevices") as? Collection<*>).orEmpty().isNotEmpty()
}
