package fluxo.conf.feat

import com.dropbox.gradle.plugins.dependencyguard.DependencyGuardConfiguration
import org.gradle.api.Action

// This file may name dependency-guard and Gradle types only. The guard task keeps the filter below
// in the configuration cache, and loading a cached lambda makes the JVM resolve every method
// signature of the file that declares it. Beside a function that takes an AGP type, the filter
// broke `check` in each multi-module build without AGP (NoClassDefFoundError: …/variant/Variant).

internal val COMMON_CONFIGURATION = Action<DependencyGuardConfiguration> {
    artifacts = true
    modules = true
}

internal val RELEASE_CONFIGURATION = Action<DependencyGuardConfiguration> {
    COMMON_CONFIGURATION.execute(this)
    allowedFilter = { dependency -> !isTestLibrary(dependency) }
}
