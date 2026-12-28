plugins {
    alias(libs.plugins.gradle.plugin.publish)
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.sam.receiver)
    alias(libs.plugins.build.config)
}

val pluginDir = "fluxo-kmp-conf"
val pluginId = libs.plugins.fluxo.conf.get().pluginId
version = libs.versions.version.get()

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    sourceSets.main {
        kotlin.srcDir("../$pluginDir/src/main/kotlin")
        kotlin.srcDir("../fluxo-kmp-conf-settings/src/shared/kotlin")
    }

    explicitApi()
    compilerOptions {
        @Suppress("MaxLineLength")
        freeCompilerArgs.addAll(
            // Kotlin's assignment overloading for Gradle plugins.
            // Lookup the Gradle repo for more details. Also:
            // https://stackoverflow.com/a/76022933/1816338.
            "-P=plugin:org.jetbrains.kotlin.assignment:annotation=org.gradle.api.SupportsKotlinAssignmentOverloading",
        )
        optIn.add("kotlin.contracts.ExperimentalContracts")
        suppressWarnings = true
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

// https://github.com/gradle/gradle/blob/4817230/build-logic/kotlin-dsl/src/main/kotlin/gradlebuild.kotlin-dsl-sam-with-receiver.gradle.kts#L22
samWithReceiver {
    annotation(requireNotNull(HasImplicitReceiver::class.qualifiedName))
}

gradlePlugin {
    plugins {
        create("$pluginDir-buildSrc") {
            id = pluginId
            implementationClass = "fluxo.conf.FluxoKmpConfPlugin"
        }
    }
}

apply(from = "../$pluginDir/engine.gradle.kts")

develocity {
    // https://docs.gradle.com/develocity/gradle-plugin/current/
    buildScan {
        publishing.onlyIf { false }
        termsOfUseUrl.set("https://gradle.com/help/legal-terms-of-use")
        termsOfUseAgree.set("yes")
    }
}
