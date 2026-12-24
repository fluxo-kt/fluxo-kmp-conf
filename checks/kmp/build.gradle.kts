import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.plugin.KotlinHierarchyTemplate
import org.jetbrains.kotlin.gradle.targets.web.yarn.BaseYarnRootExtension

// The `pinned` bundle holds security minimums, but fluxo applies it only after Gradle has loaded
// this build's classpath. Constraints here apply while it resolves; they only raise versions.
buildscript {
    dependencies {
        constraints {
            for (dep in libs.bundles.pinned.get()) add("classpath", dep.toString())
        }
    }
}

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    // AGP 9.0+ rejects `com.android.library` + `kotlin("multiplatform")` co-application
    // (see https://kotlinlang.org/docs/multiplatform/multiplatform-project-agp-9-migration.html).
    // The KMP-aware plugin auto-creates the `android` KMP target via the `kotlin { android { } }`
    // DSL block, replacing the legacy `androidTarget()` call below.
    alias(libs.plugins.android.kotlinMultiplatformLib)
    alias(libs.plugins.gradle.doctor) apply false
    alias(libs.plugins.vanniktech.mvn.publish)
    id("io.github.fluxo-kt.fluxo-kmp-conf")
}

val manual = false

fkcSetupMultiplatform(
    config = {
        kotlinLangVersion = "last"
        kotlinApiVersion = "last"
        javaLangTarget = "current"
        kotlinCoreLibraries = ""
        experimentalLatestCompilation = true
        latestSettingsForTests = true
        setupVerification = true
        enableGenericAndroidLint = true
        enableGradleDoctor = true
        enablePublication = true
        // A root project's Gradle group is empty, and Maven publications need one.
        group = "io.github.fluxo-kt.checks"
        // Verifies Fluxo's auto-config of `kotlin.android { }` from FluxoConfigurationExtension.
        androidNamespace = "io.github.fluxo_kt.fluxo_kmp_conf.checks.kmp"
        androidCompileSdk = 34
        androidMinSdk = 24
    },
    kmp = { if (!manual) allDefaultTargets() },
    kotlin = {
        if (manual) {
            @OptIn(ExperimentalKotlinGradlePluginApi::class)
            applyDefaultHierarchyTemplate(KotlinHierarchyTemplate.fluxoKmpConf)

            jvm()
            // The `android { }` block (provided by `com.android.kotlin.multiplatform.library`)
            // creates the android KMP target. No explicit `androidTarget()` — AGP 9 hard-rejects it.
            // namespace/compileSdk/minSdk are auto-applied by Fluxo from `androidNamespace` etc.
            @Suppress("UnstableApiUsage")
            android {}

            js {
                browser()
                nodejs()
            }
            @OptIn(ExperimentalWasmDsl::class)
            wasmJs {
                browser()
                nodejs()
                d8()
            }

            iosX64()
            iosArm64()
            iosSimulatorArm64()

            // The compat helpers skip the x64 and arm32 targets that the build's Kotlin no
            // longer compiles (an ERROR-level deprecation from Kotlin 2.5).
            watchosCompat()
            tvosCompat()
            macosCompat()

            linuxX64()
            linuxArm64()

            mingwX64()
        }
    },
)

// Mocha's current transitive ranges still admit vulnerable versions; keep the
// fixture lockfile on patched versions until Mocha moves its own ranges.
listOf("kotlinYarn", "kotlinWasmYarn").forEach { extensionName ->
    extensions.findByName(extensionName)?.let { extension ->
        (extension as BaseYarnRootExtension).apply {
            resolution("diff", "8.0.3")
            // Newest 4.x: earlier 4.x releases carry DoS advisories; the tooling requests ^4.
            resolution("js-yaml", "4.3.2")
            resolution("serialize-javascript", "7.1.3")
            // Scoped to the requesters of the vulnerable majors (glob 9–14.0.1, minimatch 7–11.0.0):
            // a bare pin would also move karma's and rimraf's glob 7 / minimatch 3 to the new majors,
            // whose API differs, though no advisory covers those old majors. `**/` matches any depth: a top-level-only path
            // (`mocha/glob`) left the vulnerable copies in place.
            resolution("**/mocha/glob", "14.0.9")
            resolution("**/mocha/minimatch", "11.0.22")
            resolution("**/karma-webpack/minimatch", "11.0.22")
        }
    }
}
